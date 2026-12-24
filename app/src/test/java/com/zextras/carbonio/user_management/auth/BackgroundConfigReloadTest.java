// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.benmanes.caffeine.cache.Ticker;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import com.zextras.carbonio.user_management.cache.UserInfoCache;
import com.zextras.carbonio.user_management.cache.UserMyselfCache;
import com.zextras.carbonio.user_management.ldap.AccountResolver;
import com.zextras.carbonio.user_management.ldap.CachedDirectory;
import com.zextras.carbonio.user_management.ldap.CountingLdap;
import com.zextras.carbonio.user_management.ldap.LdapDirectory;
import com.zextras.carbonio.user_management.ldap.LdapSettings;
import com.zextras.carbonio.user_management.ldap.LdapUserDirectory;
import com.zextras.carbonio.user_management.service.UserService;
import com.zextras.carbonio.user_management.testsupport.RedisTestServer;
import com.zextras.carbonio.user_management.logging.LogCapture;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.LDAPInterface;
import com.unboundid.ldap.sdk.ResultCode;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;

class BackgroundConfigReloadTest {

  private static final String BASE = "dc=root";
  private static final String ACCOUNT_ID = "11111111-2222-3333-4444-555555555555";
  private static final String KEY_HEX =
      "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
  private static final long T0_MILLIS = 1_800_000_000_000L;
  private static final long TTL_SECONDS = 900;

  private InMemoryDirectoryServer server;
  private final AtomicLong nanos = new AtomicLong();
  private LdapUserDirectory directory;
  private UserService service;
  private UserMyselfCache myselfCache;
  private CountingLdap counting;
  private final ConfigGate gate = new ConfigGate();
  private ConfiguredTokenRegistry registry;
  private AuthTokenVerifier verifier;
  private CachedDirectory cachedDirectory;

  private final Clock clock =
      new Clock() {
        @Override
        public ZoneId getZone() {
          return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
          return this;
        }

        @Override
        public Instant instant() {
          return Instant.ofEpochMilli(millis());
        }

        @Override
        public long millis() {
          return T0_MILLIS + TimeUnit.NANOSECONDS.toMillis(nanos.get());
        }
      };

  @BeforeEach
  void setUp() throws Exception {
    InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig(BASE, "cn=zimbra");
    config.setSchema(null);
    server = new InMemoryDirectoryServer(config);
    server.startListening();
    server.add("dn: " + BASE, "objectClass: domain", "dc: root");
    server.add("dn: cn=zimbra", "objectClass: organizationalRole", "cn: zimbra");
    server.add(
        "dn: cn=config,cn=zimbra",
        "objectClass: zimbraGlobalConfig",
        "cn: config",
        "zimbraAuthTokenKey: 0:1600000000000:" + KEY_HEX);
    server.add(
        "dn: uid=user," + BASE,
        "objectClass: zimbraAccount",
        "uid: user",
        "zimbraId: " + ACCOUNT_ID,
        "zimbraMailDeliveryAddress: user@example.com",
        "zimbraAuthTokens: 12345|" + (T0_MILLIS + 7_200_000) + "|carbonio",
        "zimbraAuthTokenValidityValue: 2");

    counting = new CountingLdap(server.getConnectionPool(1));
    Ticker ticker = nanos::get;
    CachedDirectory cached =
        new CachedDirectory(
            new LdapDirectory(gate.proxy(counting.ldap()), BASE),
            TestCacheSettings.of(TTL_SECONDS, ticker),
            ticker,
            LdapSettings.defaults());
    registry = new ConfiguredTokenRegistry(cached, LdapSettings.defaults());
    verifier = new AuthTokenVerifier(cached, clock, registry);
    cachedDirectory = cached;
    directory = new LdapUserDirectory(cached, new AccountResolver(cached), verifier, clock);
    myselfCache = new UserMyselfCache(TestCacheSettings.of(TTL_SECONDS, ticker), ticker, clock);
    service =
        new UserService(
            directory,
            new UserInfoCache(TestCacheSettings.of(TTL_SECONDS, ticker), ticker),
            myselfCache,
            LdapSettings.defaults(),
            verifier);
  }

  @AfterEach
  void tearDown() {
    registry.shutdown();
    server.shutDown(true);
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.flushAll();
    }
  }

  private static final class ConfigGate {

    final AtomicInteger reads = new AtomicInteger();
    volatile CountDownLatch latch = new CountDownLatch(0);
    volatile boolean down;

    LDAPInterface proxy(LDAPInterface delegate) {
      return (LDAPInterface)
          Proxy.newProxyInstance(
              LDAPInterface.class.getClassLoader(),
              new Class<?>[] {LDAPInterface.class},
              (p, method, args) -> {
                if (method.getName().equals("getEntry")
                    && "cn=config,cn=zimbra".equals(String.valueOf(args[0]))) {
                  reads.incrementAndGet();
                  latch.await();
                  if (down) {
                    throw new LDAPException(ResultCode.SERVER_DOWN, "down");
                  }
                }
                try {
                  return method.invoke(delegate, args);
                } catch (InvocationTargetException e) {
                  throw e.getCause();
                }
              });
    }
  }

  private void setBackend(String url) throws Exception {
    server.modify(
        "cn=config,cn=zimbra",
        new Modification(ModificationType.REPLACE, "zimbraEphemeralBackendURL", url));
  }

  private void registerInRedis(boolean registered) {
    try (Jedis jedis = RedisTestServer.connect()) {
      String key = "ACCOUNT|" + ACCOUNT_ID + "|zimbraAuthTokens|12345";
      if (registered) {
        jedis.psetex(key, 3_600_000, "v");
      } else {
        jedis.del(key);
      }
    }
  }

  private String cachedHitScenario(String initialUrl) throws Exception {
    setBackend(initialUrl);
    nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
    cachedDirectory.reloadConfig(cachedDirectory.now());
    registerInRedis(true);
    String token = token();
    assertThat(service.getUserMyself(token)).isPresent();
    advanceSeconds(600);
    cachedDirectory.reloadSessionAccount(ACCOUNT_ID);
    myselfCache.invalidateByToken(token);
    assertThat(service.getUserMyself(token)).isPresent();
    advanceSeconds(350);
    assertThat(cachedDirectory.cachedConfig()).isEmpty();
    assertThat(myselfCache.getByToken(token)).isPresent();
    gate.reads.set(0);
    return token;
  }

  private void awaitConfigCached() throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (cachedDirectory.cachedConfig().isEmpty() && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertThat(cachedDirectory.cachedConfig()).isPresent();
  }

  private void awaitReads(int expected) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (gate.reads.get() < expected && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertThat(gate.reads.get()).isEqualTo(expected);
  }

  @Test
  void aFreshConfigIsNotReloadedByCachedHits() throws Exception {
    String token = token();
    assertThat(service.getUserMyself(token)).isPresent();
    advanceSeconds(1);
    gate.reads.set(0);

    for (int i = 0; i < 5; i++) {
      assertThat(service.getUserMyself(token)).isPresent();
    }
    Thread.sleep(200);

    assertThat(gate.reads.get()).isZero();
  }

  @Test
  void anExpiredConfigIsReloadedOnceInTheBackgroundWhateverTheNumberOfConcurrentHits()
      throws Exception {
    String token = cachedHitScenario("ldap://default");
    gate.latch = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(16);
    try {
      List<Future<Boolean>> hits = new ArrayList<>();
      for (int i = 0; i < 32; i++) {
        hits.add(executor.submit(() -> service.getUserMyself(token).isPresent()));
      }
      for (Future<Boolean> hit : hits) {
        assertThat(hit.get(5, TimeUnit.SECONDS)).isTrue();
      }
      awaitReads(1);
      Thread.sleep(200);
      assertThat(gate.reads.get()).isEqualTo(1);
    } finally {
      gate.latch.countDown();
      executor.shutdownNow();
    }
    awaitConfigCached();
    assertThat(gate.reads.get()).isEqualTo(1);
    for (int i = 0; i < 5; i++) {
      assertThat(service.getUserMyself(token)).isPresent();
    }
    Thread.sleep(200);
    assertThat(gate.reads.get()).isEqualTo(1);
  }

  @Test
  void aCachedHitReturnsWhileTheReloadIsStillBlocked() throws Exception {
    String token = cachedHitScenario("ldap://default");
    gate.latch = new CountDownLatch(1);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      long started = System.nanoTime();
      Future<Boolean> hit = executor.submit(() -> service.getUserMyself(token).isPresent());
      assertThat(hit.get(5, TimeUnit.SECONDS)).isTrue();
      long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

      assertThat(elapsedMillis).isLessThan(1_000);
      awaitReads(1);
      assertThat(cachedDirectory.cachedConfig()).isEmpty();
    } finally {
      gate.latch.countDown();
      executor.shutdownNow();
    }
    awaitConfigCached();
  }

  @Test
  void theSwitchFromRedisToLdapHappensOnTheNextRequestWithoutAnyCacheMiss() throws Exception {
    String token = cachedHitScenario(RedisTestServer.url());
    setBackend("ldap://default");

    assertThat(service.getUserMyself(token)).isPresent();
    awaitConfigCached();
    registerInRedis(false);

    assertThat(service.getUserMyself(token)).isPresent();
    assertThat(service.getUserMyself(token)).isPresent();
  }

  @Test
  void theSwitchFromLdapToRedisHappensOnTheNextRequestWithoutAnyCacheMiss() throws Exception {
    String token = cachedHitScenario("ldap://default");
    registerInRedis(false);
    setBackend(RedisTestServer.url());

    assertThat(service.getUserMyself(token)).isPresent();
    awaitConfigCached();

    assertThat(service.getUserMyself(token)).isEmpty();
  }

  @Test
  void aReloadFailingBecauseLdapIsDownNeverFailsAHitNorLogsPerRequest() throws Exception {
    String token = cachedHitScenario(RedisTestServer.url());
    gate.down = true;
    try (LogCapture log = new LogCapture()) {
      for (int i = 0; i < 10; i++) {
        assertThat(service.getUserMyself(token)).isPresent();
      }
      awaitReads(1);
      Thread.sleep(300);
      for (int i = 0; i < 10; i++) {
        assertThat(service.getUserMyself(token)).isPresent();
      }
      Thread.sleep(200);

      assertThat(gate.reads.get()).isEqualTo(1);
      assertThat(log.lines()).filteredOn(line -> line.startsWith("ERROR")).isEmpty();
      assertThat(log.lines())
          .filteredOn(line -> line.startsWith("WARN") && line.contains("global config"))
          .hasSize(1);

      advanceSeconds(11);
      assertThat(service.getUserMyself(token)).isPresent();
      awaitReads(2);
      Thread.sleep(300);

      assertThat(log.lines())
          .filteredOn(line -> line.startsWith("WARN") && line.contains("global config"))
          .hasSize(1);
    }
    gate.down = false;
    advanceSeconds(11);
    assertThat(service.getUserMyself(token)).isPresent();
    awaitConfigCached();
  }

  private String token() {
    return token("12345");
  }

  private String token(String tokenId) {
    Map<String, String> claims = new LinkedHashMap<>();
    claims.put("id", ACCOUNT_ID);
    claims.put("exp", Long.toString(T0_MILLIS + 7_200_000));
    claims.put("type", "zimbra");
    claims.put("tid", tokenId);
    claims.put("vv", "2");
    claims.put("version", "carbonio");
    return AuthTokenVerifierTest.token("0", KEY_HEX, claims);
  }

  private void advanceSeconds(long seconds) {
    nanos.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
  }
}
