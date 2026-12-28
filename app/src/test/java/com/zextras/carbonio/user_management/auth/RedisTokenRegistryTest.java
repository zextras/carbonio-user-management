// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zextras.carbonio.user_management.auth.EphemeralBackend.Redis;
import com.zextras.carbonio.user_management.auth.RedisTokenRegistry.RetiredException;
import com.zextras.carbonio.user_management.logging.LogCapture;
import com.zextras.carbonio.user_management.testsupport.Concurrency;
import com.zextras.carbonio.user_management.testsupport.FakeTime;
import com.zextras.carbonio.user_management.testsupport.Ports;
import com.zextras.carbonio.user_management.testsupport.RedisTestServer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;

class RedisTokenRegistryTest {

  private static final String ACCOUNT = "11111111-2222-3333-4444-555555555555";

  @RegisterExtension final Concurrency threads = new Concurrency();
  private final List<AutoCloseable> toClose = new ArrayList<>();

  @AfterEach
  void tearDown() throws Exception {
    RedisTestServer.unpause();
    for (AutoCloseable closeable : toClose) {
      closeable.close();
    }
    RedisTestServer.flush();
  }

  private static AuthTokenClaims token(int tokenId) {
    return new AuthTokenClaims(ACCOUNT, 4_000_000_000_000L, "zimbra", tokenId, false);
  }

  private static Redis backend(int port) {
    return new Redis(RedisTestServer.host(), port);
  }

  private static RedisSettings settings(int poolSize, long maxWaitMillis) {
    return new RedisSettings(poolSize, maxWaitMillis, 1_000, 1_000);
  }

  private RedisTokenRegistry registry() {
    RedisTokenRegistry registry =
        new RedisTokenRegistry(backend(RedisTestServer.port()), RedisSettings.defaults());
    toClose.add(registry);
    return registry;
  }

  @ParameterizedTest
  @CsvSource({"false, ACCOUNT", "true, CALRESOURCE"})
  void theKeyIsTheMailboxLocationOfTheRegisteredToken(boolean calendarResource, String prefix) {
    assertThat(RedisTokenRegistry.key(calendarResource, ACCOUNT, 12345))
        .isEqualTo(prefix + "|" + ACCOUNT + "|zimbraAuthTokens|12345");
  }

  @Test
  void aTokenIsRegisteredWhenItsKeyExistsWhateverTheValue() {
    RedisTokenRegistry registry = registry();
    try (Jedis jedis = RedisTestServer.client()) {
      jedis.set("ACCOUNT|" + ACCOUNT + "|zimbraAuthTokens|42", "8.8.15");
    }

    assertThat(registry.isRegistered(false, token(42))).isTrue();
    assertThat(registry.isRegistered(false, token(43))).isFalse();
  }

  @Test
  void anUnreachableRedisFailsWithTheUnavailableExceptionAfterOneRetry() {
    Redis backend = backend(Ports.closedPort());
    CountingPool pool = new CountingPool(backend, settings(8, 1_000));
    RedisTokenRegistry registry = new RedisTokenRegistry(backend, pool);
    toClose.add(registry);

    assertThatThrownBy(() -> registry.isRegistered(false, token(1)))
        .isInstanceOf(TokenStoreUnavailableException.class);
    assertThat(pool.borrows).hasValue(2);
  }

  @Test
  void aTimeoutFailsFastWithoutRetry() {
    Redis backend = backend(RedisTestServer.port());
    CountingPool pool = new CountingPool(backend, settings(8, 1_000));
    RedisTokenRegistry registry = new RedisTokenRegistry(backend, pool);
    toClose.add(registry);
    RedisTestServer.pause();

    long started = System.nanoTime();
    assertThatThrownBy(() -> registry.isRegistered(false, token(1)))
        .isInstanceOf(TokenStoreUnavailableException.class);
    long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

    assertThat(pool.borrows).hasValue(1);
    assertThat(elapsedMillis).isBetween(500L, 2_500L);
  }

  @Test
  void anExhaustedPoolFailsAfterTheMaxWaitWithoutRetry() {
    Redis backend = backend(RedisTestServer.port());
    JedisPool pool = RedisTokenRegistry.newPool(backend, settings(1, 200));
    toClose.add(pool);
    RedisTokenRegistry registry = new RedisTokenRegistry(backend, pool);
    toClose.add(registry);

    try (Jedis held = pool.getResource()) {
      long started = System.nanoTime();
      assertThatThrownBy(() -> registry.isRegistered(false, token(1)))
          .isInstanceOf(TokenStoreUnavailableException.class);
      long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

      assertThat(elapsedMillis).isBetween(150L, 1_500L);
      assertThat(held.isConnected()).isTrue();
    }
  }

  @Test
  void aBrokenConnectionIsRetriedOnceOnAFreshConnection() {
    Redis backend = backend(RedisTestServer.port());
    CountingPool pool = new CountingPool(backend, settings(8, 1_000));
    RedisTokenRegistry registry = new RedisTokenRegistry(backend, pool);
    toClose.add(registry);
    try (Jedis jedis = RedisTestServer.client()) {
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

    assertThat(registry.isRegistered(false, token(5))).isTrue();
    assertThat(pool.borrows).hasValue(2);
    assertThat(registry.isRegistered(false, token(5))).isTrue();
    assertThat(pool.borrows).hasValue(3);
  }

  @Test
  void warningsAreRateLimitedAndRecoveryIsLoggedOnlyAfterAQuietPeriod() {
    Redis backend = backend(RedisTestServer.port());
    JedisPool pool = RedisTokenRegistry.newPool(backend, settings(8, 1_000));
    toClose.add(pool);
    FakeTime time = new FakeTime(1_000_000_000L);
    RedisTokenRegistry registry = new RedisTokenRegistry(backend, pool, time.ticker()::read);
    toClose.add(registry);
    try (LogCapture log = new LogCapture()) {
      assertThat(registry.isRegistered(false, token(1))).isFalse();
      RedisTestServer.pause();

      for (int i = 0; i < 3; i++) {
        assertThatThrownBy(() -> registry.isRegistered(false, token(1)))
            .isInstanceOf(TokenStoreUnavailableException.class);
      }
      assertThat(log.lines()).filteredOn(line -> line.startsWith("WARN")).hasSize(1);

      time.advanceNanos(TimeUnit.SECONDS.toNanos(29));
      assertThatThrownBy(() -> registry.isRegistered(false, token(1)))
          .isInstanceOf(TokenStoreUnavailableException.class);
      assertThat(log.lines()).filteredOn(line -> line.startsWith("WARN")).hasSize(1);

      RedisTestServer.unpause();
      assertThat(registry.isRegistered(false, token(1))).isFalse();
      assertThat(log.lines()).noneMatch(line -> line.contains("available again"));

      time.advanceNanos(TimeUnit.SECONDS.toNanos(31));
      assertThat(registry.isRegistered(false, token(1))).isFalse();
      assertThat(registry.isRegistered(false, token(1))).isFalse();
      assertThat(log.lines())
          .filteredOn(line -> line.startsWith("INFO") && line.contains("available again"))
          .hasSize(1);

      RedisTestServer.pause();
      assertThatThrownBy(() -> registry.isRegistered(false, token(1)))
          .isInstanceOf(TokenStoreUnavailableException.class);
      assertThat(log.lines()).filteredOn(line -> line.startsWith("WARN")).hasSize(2);
      assertThat(log.lines()).noneMatch(line -> line.contains(ACCOUNT));
    }
  }

  @Test
  void closingWaitsForTheRequestsInFlightAndLaterRequestsAreTurnedAway() throws Exception {
    Redis backend = backend(RedisTestServer.port());
    CountDownLatch borrowing = new CountDownLatch(1);
    CountDownLatch proceed = new CountDownLatch(1);
    CountingPool pool =
        new CountingPool(backend, RedisSettings.defaults()) {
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
    CompletableFuture<Boolean> inFlight =
        threads.onThread(() -> registry.isRegistered(false, token(1)));
    assertThat(borrowing.await(5, TimeUnit.SECONDS)).isTrue();

    registry.close();
    registry.close();
    assertThat(pool.closes).hasValue(0);

    proceed.countDown();
    assertThat(inFlight.get(5, TimeUnit.SECONDS)).isFalse();
    assertThat(pool.closes).hasValue(1);
    assertThatThrownBy(() -> registry.isRegistered(false, token(1)))
        .isInstanceOf(RetiredException.class);
  }
}
