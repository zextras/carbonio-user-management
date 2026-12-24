// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.REDIS_CONNECT_TIMEOUT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.REDIS_SOCKET_TIMEOUT_MILLIS;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.auth.EphemeralBackend.Redis;
import com.zextras.carbonio.user_management.ldap.CachedDirectory.SessionAccount;
import com.zextras.carbonio.user_management.ldap.CompactAccount;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.exceptions.JedisConnectionException;
import redis.clients.jedis.exceptions.JedisException;
import redis.clients.jedis.util.Pool;

public final class RedisTokenRegistry implements TokenRegistry, AutoCloseable {

  private static final Logger logger = LoggerFactory.getLogger(RedisTokenRegistry.class);
  private static final long NEVER = Long.MIN_VALUE;
  private static final long WARN_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30);
  private static final long QUIET_PERIOD_NANOS = TimeUnit.SECONDS.toNanos(30);

  private final String address;
  private final Pool<Jedis> pool;
  private final AtomicInteger users = new AtomicInteger(1);
  private final AtomicBoolean failing = new AtomicBoolean();
  private final AtomicLong lastFailure = new AtomicLong();
  private final AtomicLong lastWarning = new AtomicLong(NEVER);
  private final AtomicLong suppressed = new AtomicLong();
  private final LongSupplier clock;
  private final AtomicBoolean closed = new AtomicBoolean();

  RedisTokenRegistry(Redis backend) {
    this(backend, newPool(backend));
  }

  RedisTokenRegistry(Redis backend, Pool<Jedis> pool) {
    this(backend, pool, System::nanoTime);
  }

  RedisTokenRegistry(Redis backend, Pool<Jedis> pool, LongSupplier clock) {
    this.address = backend.host() + ":" + backend.port();
    this.pool = pool;
    this.clock = clock;
  }

  static JedisPool newPool(Redis backend) {
    return new JedisPool(
        poolConfig(backend), new HostAndPort(backend.host(), backend.port()), clientConfig());
  }

  static JedisPoolConfig poolConfig(Redis backend) {
    JedisPoolConfig config = new JedisPoolConfig();
    config.setMaxTotal(backend.poolSize());
    config.setMaxIdle(Math.min(config.getMaxIdle(), backend.poolSize()));
    config.setMaxWait(Duration.ofMillis(backend.maxWaitMillis()));
    config.setJmxEnabled(false);
    return config;
  }

  static DefaultJedisClientConfig clientConfig() {
    return DefaultJedisClientConfig.builder()
        .connectionTimeoutMillis(REDIS_CONNECT_TIMEOUT_MILLIS)
        .socketTimeoutMillis(REDIS_SOCKET_TIMEOUT_MILLIS)
        .build();
  }

  static String key(boolean calendarResource, String accountId, int tokenId) {
    return (calendarResource ? "CALRESOURCE|" : "ACCOUNT|")
        + accountId
        + "|zimbraAuthTokens|"
        + tokenId;
  }

  @Override
  public Optional<SessionAccount> authorize(
      Entry config, SessionAccount account, AuthTokenClaims token) {
    if (isRegistered(account.account(), token)) {
      return Optional.of(account);
    }
    logger.debug("Auth token not registered in Redis for account {}", token.accountId());
    return Optional.empty();
  }

  @Override
  public boolean revalidatesCachedResults() {
    return true;
  }

  @Override
  public boolean isRegistered(CompactAccount account, AuthTokenClaims token) {
    if (!acquire()) {
      throw new RetiredException();
    }
    try {
      boolean registered =
          exists(key(account.calendarResource(), token.accountId(), token.tokenId()));
      recovered();
      return registered;
    } finally {
      release();
    }
  }

  private boolean exists(String key) {
    try {
      return get(key);
    } catch (JedisConnectionException e) {
      if (isTimeout(e)) {
        throw failed(e);
      }
      pool.clear();
      try {
        return get(key);
      } catch (JedisException retry) {
        throw failed(retry);
      }
    } catch (JedisException e) {
      throw failed(e);
    }
  }

  private boolean get(String key) {
    try (Jedis jedis = pool.getResource()) {
      return jedis.get(key) != null;
    }
  }

  private static boolean isTimeout(Throwable error) {
    for (Throwable t = error; t != null; t = t.getCause()) {
      if (t instanceof SocketTimeoutException) {
        return true;
      }
    }
    return false;
  }

  private TokenStoreUnavailableException failed(JedisException e) {
    long now = clock.getAsLong();
    lastFailure.set(now);
    failing.set(true);
    long warned = lastWarning.get();
    if ((warned == NEVER || now - warned >= WARN_INTERVAL_NANOS)
        && lastWarning.compareAndSet(warned, now)) {
      Throwable root = e;
      while (root.getCause() != null) {
        root = root.getCause();
      }
      logger.warn(
          "Redis token store {} is unavailable ({}: {}); /myself answers 424 until it recovers,"
              + " {} earlier failures not logged, at most one warning every 30 s",
          address,
          root.getClass().getSimpleName(),
          root.getMessage(),
          suppressed.getAndSet(0));
    } else {
      suppressed.incrementAndGet();
      logger.debug("Redis token store {} still unavailable", address, e);
    }
    return new TokenStoreUnavailableException("Redis token store unavailable", e);
  }

  private void recovered() {
    if (failing.get()
        && clock.getAsLong() - lastFailure.get() >= QUIET_PERIOD_NANOS
        && failing.compareAndSet(true, false)) {
      logger.info("Redis token store {} is available again", address);
    }
  }

  private boolean acquire() {
    int count;
    do {
      count = users.get();
      if (count == 0) {
        return false;
      }
    } while (!users.compareAndSet(count, count + 1));
    return true;
  }

  private void release() {
    if (users.decrementAndGet() == 0) {
      pool.close();
    }
  }

  @Override
  public void close() {
    if (closed.compareAndSet(false, true)) {
      release();
    }
  }

  static final class RetiredException extends RuntimeException {
    RetiredException() {
      super(null, null, false, false);
    }
  }
}
