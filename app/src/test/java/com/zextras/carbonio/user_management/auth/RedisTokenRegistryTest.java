// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zextras.carbonio.user_management.auth.EphemeralBackend.Redis;
import com.zextras.carbonio.user_management.auth.RedisTokenRegistry.RetiredException;
import com.zextras.carbonio.user_management.ldap.CompactAccount;
import com.zextras.carbonio.user_management.logging.LogCapture;
import com.zextras.carbonio.user_management.testsupport.RedisTestServer;
import com.zextras.carbonio.user_management.testsupport.TestAccounts;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;

class RedisTokenRegistryTest {

  private static final String ACCOUNT = "11111111-2222-3333-4444-555555555555";

  private final List<AutoCloseable> toClose = new ArrayList<>();

  @AfterEach
  void tearDown() throws Exception {
    RedisTestServer.unpause();
    for (AutoCloseable closeable : toClose) {
      closeable.close();
    }
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.flushAll();
    }
  }

  private static final CompactAccount ACCT = TestAccounts.account(ACCOUNT, false);
  private static final CompactAccount RESOURCE = TestAccounts.account(ACCOUNT, true);

  private static AuthTokenClaims token(int tokenId) {
    return new AuthTokenClaims(ACCOUNT, 4_000_000_000_000L, "zimbra", tokenId, false);
  }

  private static Redis backend(int port, int poolSize, long maxWaitMillis) {
    return new Redis(RedisTestServer.host(), port, poolSize, maxWaitMillis);
  }

  private RedisTokenRegistry registry() {
    return registry(backend(RedisTestServer.port(), 8, 1_000));
  }

  private RedisTokenRegistry registry(Redis backend) {
    RedisTokenRegistry registry = new RedisTokenRegistry(backend);
    toClose.add(registry);
    return registry;
  }

  @Test
  void theKeyIsTheMailboxLocationOfTheRegisteredToken() {
    assertThat(RedisTokenRegistry.key(false, ACCOUNT, 12345))
        .isEqualTo("ACCOUNT|" + ACCOUNT + "|zimbraAuthTokens|12345");
    assertThat(RedisTokenRegistry.key(true, ACCOUNT, 12345))
        .isEqualTo("CALRESOURCE|" + ACCOUNT + "|zimbraAuthTokens|12345");
  }

  @Test
  void aTokenIsRegisteredWhenItsKeyExistsWhateverTheValue() {
    RedisTokenRegistry registry = registry();
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.set("ACCOUNT|" + ACCOUNT + "|zimbraAuthTokens|42", "8.8.15");
    }

    assertThat(registry.isRegistered(ACCT, token(42))).isTrue();
    assertThat(registry.isRegistered(ACCT, token(43))).isFalse();
  }

  @Test
  void theKeyIsCaseSensitiveAndAccountScoped() {
    RedisTokenRegistry registry = registry();
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.set("account|" + ACCOUNT + "|zimbraAuthTokens|42", "v");
      jedis.set("Account|" + ACCOUNT + "|zimbraAuthTokens|42", "v");
      jedis.set("ACCOUNT|99999999-2222-3333-4444-555555555555|zimbraAuthTokens|42", "v");
    }

    assertThat(registry.isRegistered(ACCT, token(42))).isFalse();
  }

  @Test
  void aCalendarResourceUsesTheCalresourcePrefix() {
    RedisTokenRegistry registry = registry();
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.set("CALRESOURCE|" + ACCOUNT + "|zimbraAuthTokens|42", "v");
    }

    assertThat(registry.isRegistered(RESOURCE, token(42))).isTrue();
    assertThat(registry.isRegistered(ACCT, token(42))).isFalse();
  }

  @Test
  void aDeletedKeyIsSeenAtOnce() {
    RedisTokenRegistry registry = registry();
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.set(RedisTokenRegistry.key(false, ACCOUNT, 7), "v");
      assertThat(registry.isRegistered(ACCT, token(7))).isTrue();

      jedis.del(RedisTokenRegistry.key(false, ACCOUNT, 7));
    }

    assertThat(registry.isRegistered(ACCT, token(7))).isFalse();
  }

  @Test
  void anExpiredKeyIsNotRegistered() throws Exception {
    RedisTokenRegistry registry = registry();
    assertThat(registry.isRegistered(ACCT, token(7))).isFalse();
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.psetex(RedisTokenRegistry.key(false, ACCOUNT, 7), 2_000, "v");
    }
    assertThat(registry.isRegistered(ACCT, token(7))).isTrue();

    Thread.sleep(2_500);

    assertThat(registry.isRegistered(ACCT, token(7))).isFalse();
  }

  @Test
  void anUnreachableRedisFailsWithTheUnavailableExceptionAfterOneRetry() {
    Redis backend = backend(RedisTestServer.closedPort(), 8, 1_000);
    CountingPool pool = new CountingPool(backend);
    RedisTokenRegistry registry = new RedisTokenRegistry(backend, pool);
    toClose.add(registry);

    assertThatThrownBy(() -> registry.isRegistered(ACCT, token(1)))
        .isInstanceOf(TokenStoreUnavailableException.class);
    assertThat(pool.borrows).hasValue(2);
  }

  @Test
  void aTimeoutFailsFastWithoutRetry() {
    Redis backend = backend(RedisTestServer.port(), 8, 1_000);
    CountingPool pool = new CountingPool(backend);
    RedisTokenRegistry registry = new RedisTokenRegistry(backend, pool);
    toClose.add(registry);
    RedisTestServer.pause();

    long started = System.nanoTime();
    assertThatThrownBy(() -> registry.isRegistered(ACCT, token(1)))
        .isInstanceOf(TokenStoreUnavailableException.class);
    long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

    assertThat(pool.borrows).hasValue(1);
    assertThat(elapsedMillis).isBetween(500L, 2_500L);
  }

  @Test
  void anExhaustedPoolFailsAfterTheMaxWaitWithoutRetry() {
    Redis backend = backend(RedisTestServer.port(), 1, 200);
    JedisPool pool = RedisTokenRegistry.newPool(backend);
    toClose.add(pool);
    RedisTokenRegistry registry = new RedisTokenRegistry(backend, pool);
    toClose.add(registry);

    try (Jedis held = pool.getResource()) {
      long started = System.nanoTime();
      assertThatThrownBy(() -> registry.isRegistered(ACCT, token(1)))
          .isInstanceOf(TokenStoreUnavailableException.class);
      long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

      assertThat(elapsedMillis).isBetween(150L, 1_500L);
      assertThat(held.isConnected()).isTrue();
    }
  }

  @Test
  void aBrokenConnectionIsRetriedOnceOnAFreshConnection() {
    Redis backend = backend(RedisTestServer.port(), 8, 1_000);
    CountingPool pool = new CountingPool(backend);
    RedisTokenRegistry registry = new RedisTokenRegistry(backend, pool);
    toClose.add(registry);
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.set(RedisTokenRegistry.key(false, ACCOUNT, 5), "v");
    }
    List<Jedis> idle = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      Jedis jedis = pool.getResource();
      jedis.ping();
      idle.add(jedis);
    }
    idle.forEach(Jedis::close);
    pool.borrows.set(0);

    RedisTestServer.killClientConnections();

    assertThat(registry.isRegistered(ACCT, token(5))).isTrue();
    assertThat(pool.borrows).hasValue(2);
    assertThat(registry.isRegistered(ACCT, token(5))).isTrue();
    assertThat(pool.borrows).hasValue(3);
  }

  @Test
  void warningsAreRateLimitedAndRecoveryIsLoggedOnlyAfterAQuietPeriod() {
    Redis backend = backend(RedisTestServer.port(), 8, 1_000);
    JedisPool pool = RedisTokenRegistry.newPool(backend);
    toClose.add(pool);
    AtomicLong now = new AtomicLong(1_000_000_000L);
    RedisTokenRegistry registry = new RedisTokenRegistry(backend, pool, now::get);
    toClose.add(registry);
    try (LogCapture log = new LogCapture()) {
      assertThat(registry.isRegistered(ACCT, token(1))).isFalse();
      RedisTestServer.pause();

      for (int i = 0; i < 3; i++) {
        assertThatThrownBy(() -> registry.isRegistered(ACCT, token(1)))
            .isInstanceOf(TokenStoreUnavailableException.class);
      }
      assertThat(log.lines()).filteredOn(line -> line.startsWith("WARN")).hasSize(1);

      now.addAndGet(TimeUnit.SECONDS.toNanos(29));
      assertThatThrownBy(() -> registry.isRegistered(ACCT, token(1)))
          .isInstanceOf(TokenStoreUnavailableException.class);
      assertThat(log.lines()).filteredOn(line -> line.startsWith("WARN")).hasSize(1);

      RedisTestServer.unpause();
      assertThat(registry.isRegistered(ACCT, token(1))).isFalse();
      assertThat(log.lines()).noneMatch(line -> line.contains("available again"));

      now.addAndGet(TimeUnit.SECONDS.toNanos(31));
      assertThat(registry.isRegistered(ACCT, token(1))).isFalse();
      assertThat(registry.isRegistered(ACCT, token(1))).isFalse();
      assertThat(log.lines())
          .filteredOn(line -> line.startsWith("INFO") && line.contains("available again"))
          .hasSize(1);

      RedisTestServer.pause();
      assertThatThrownBy(() -> registry.isRegistered(ACCT, token(1)))
          .isInstanceOf(TokenStoreUnavailableException.class);
      assertThat(log.lines()).filteredOn(line -> line.startsWith("WARN")).hasSize(2);
      assertThat(log.lines()).noneMatch(line -> line.contains(ACCOUNT));
    }
  }

  @Test
  void closingWaitsForTheRequestsInFlightAndLaterRequestsAreTurnedAway() throws Exception {
    Redis backend = backend(RedisTestServer.port(), 8, 1_000);
    CountDownLatch borrowing = new CountDownLatch(1);
    CountDownLatch proceed = new CountDownLatch(1);
    CountingPool pool =
        new CountingPool(backend) {
          @Override
          public Jedis getResource() {
            borrowing.countDown();
            try {
              proceed.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            return super.getResource();
          }
        };
    RedisTokenRegistry registry = new RedisTokenRegistry(backend, pool);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<Boolean> inFlight = executor.submit(() -> registry.isRegistered(ACCT, token(1)));
      assertThat(borrowing.await(5, TimeUnit.SECONDS)).isTrue();

      registry.close();
      registry.close();
      assertThat(pool.closes).hasValue(0);

      proceed.countDown();
      assertThat(inFlight.get(5, TimeUnit.SECONDS)).isFalse();
      assertThat(pool.closes).hasValue(1);
      assertThatThrownBy(() -> registry.isRegistered(ACCT, token(1)))
          .isInstanceOf(RetiredException.class);
    } finally {
      executor.shutdownNow();
    }
  }
}
