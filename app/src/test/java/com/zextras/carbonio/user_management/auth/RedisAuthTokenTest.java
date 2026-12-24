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
import com.zextras.carbonio.user_management.ldap.CachedDirectory;
import com.zextras.carbonio.user_management.ldap.CountingLdap;
import com.zextras.carbonio.user_management.ldap.LdapDirectory;
import com.zextras.carbonio.user_management.ldap.LdapSettings;
import com.zextras.carbonio.user_management.logging.LogCapture;
import com.zextras.carbonio.user_management.testsupport.RedisTestServer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;

class RedisAuthTokenTest {

  private static final String BASE = "dc=root";
  private static final String ACCOUNT_ID = "11111111-2222-3333-4444-555555555555";
  private static final String KEY_HEX =
      "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
  private static final long NOW = 1_800_000_000_000L;
  private static final String LDAP_ONLY_TOKEN_ID = "12345";
  private static final String REDIS_ONLY_TOKEN_ID = "777";

  private InMemoryDirectoryServer server;
  private CountingLdap counting;
  private CountingLdap masterCounting;
  private CachedDirectory cachedDirectory;
  private ConfiguredTokenRegistry registry;
  private AuthTokenVerifier verifier;
  private final AtomicLong nanos = new AtomicLong();
  private final List<CountingPool> pools = new CopyOnWriteArrayList<>();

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
        "zimbraAuthTokens: " + LDAP_ONLY_TOKEN_ID + "|" + (NOW + 3_600_000) + "|carbonio");
    counting = new CountingLdap(server.getConnectionPool(1));
    masterCounting = new CountingLdap(server.getConnectionPool(1));
    LdapDirectory directory = new LdapDirectory(counting.ldap(), masterCounting.ldap(), BASE);
    Ticker ticker = nanos::get;
    cachedDirectory =
        new CachedDirectory(
            directory, TestCacheSettings.of(900, ticker), ticker, LdapSettings.defaults());
    registry =
        new ConfiguredTokenRegistry(
            cachedDirectory,
            LdapSettings.defaults(),
            backend -> {
              CountingPool pool = new CountingPool(backend);
              pools.add(pool);
              return new RedisTokenRegistry(backend, pool);
            });
    verifier =
        new AuthTokenVerifier(
            cachedDirectory, Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC), registry);
  }

  @AfterEach
  void tearDown() {
    registry.shutdown();
    server.shutDown(true);
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.flushAll();
    }
  }

  private void backend(String url) throws Exception {
    backend(url, null, null);
  }

  private void backend(String url, String poolSize, String poolTimeout) throws Exception {
    List<Modification> changes = new ArrayList<>();
    changes.add(replace("zimbraEphemeralBackendURL", url));
    changes.add(replace("zimbraSSDBResourcePoolSize", poolSize));
    changes.add(replace("zimbraSSDBResourcePoolTimeout", poolTimeout));
    server.modify("cn=config,cn=zimbra", changes);
    nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
    cachedDirectory.reloadConfig(cachedDirectory.now());
  }

  private static Modification replace(String attribute, String value) {
    return value == null
        ? new Modification(ModificationType.REPLACE, attribute)
        : new Modification(ModificationType.REPLACE, attribute, value);
  }

  private static String redisUrl() {
    return RedisTestServer.url();
  }

  private static void register(String tokenId) {
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.psetex(
          RedisTokenRegistry.key(false, ACCOUNT_ID, Integer.parseInt(tokenId)), 600_000, "v");
    }
  }

  private static void unregister(String tokenId) {
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.del(RedisTokenRegistry.key(false, ACCOUNT_ID, Integer.parseInt(tokenId)));
    }
  }

  private static String token(String tokenId) {
    return token(tokenId, "zimbra");
  }

  private static String token(String tokenId, String type) {
    Map<String, String> claims = new LinkedHashMap<>();
    claims.put("id", ACCOUNT_ID);
    claims.put("exp", Long.toString(NOW + 60_000));
    claims.put("type", type);
    claims.put("tid", tokenId);
    claims.put("version", "carbonio");
    return AuthTokenVerifierTest.token("0", KEY_HEX, claims);
  }

  private long accountReads() {
    return counting.reads("zimbraId=" + ACCOUNT_ID)
        + masterCounting.reads("zimbraId=" + ACCOUNT_ID);
  }

  @Test
  void anAbsentUrlKeepsTheLdapBehaviour() {
    assertThat(verifier.verify(token(LDAP_ONLY_TOKEN_ID))).isPresent();
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isEmpty();
    assertThat(masterCounting.reads("zimbraId=" + ACCOUNT_ID)).isEqualTo(1);
    assertThat(pools).isEmpty();
  }

  @Test
  void anLdapUrlKeepsTheLdapBehaviourIncludingTheMasterReload() throws Exception {
    backend("ldap://default");
    assertThat(verifier.verify(token(LDAP_ONLY_TOKEN_ID))).isPresent();
    server.modify(
        "uid=user," + BASE,
        new Modification(
            ModificationType.ADD,
            "zimbraAuthTokens",
            REDIS_ONLY_TOKEN_ID + "|" + (NOW + 3_600_000) + "|carbonio"));
    masterCounting.reset();

    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();
    assertThat(masterCounting.reads("zimbraId=" + ACCOUNT_ID)).isEqualTo(1);
    assertThat(pools).isEmpty();
  }

  @Test
  void ldapModeNeverRevalidatesACachedResultAndNeverTouchesRedis() throws Exception {
    backend("ldap://default");
    assertThat(verifier.isRevoked(token(LDAP_ONLY_TOKEN_ID), false)).isFalse();
    assertThat(registry.revalidatesCachedResults()).isFalse();
    assertThat(pools).isEmpty();
  }

  @Test
  void redisAcceptsATokenRegisteredOnlyInRedis() throws Exception {
    backend(redisUrl());
    register(REDIS_ONLY_TOKEN_ID);

    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();
  }

  @Test
  void redisRefusesATokenRegisteredOnlyInLdapAndNeverReloadsFromTheMaster() throws Exception {
    backend(redisUrl());

    assertThat(verifier.verify(token(LDAP_ONLY_TOKEN_ID))).isEmpty();
    assertThat(masterCounting.reads("zimbraId=" + ACCOUNT_ID)).isZero();
    assertThat(accountReads()).isEqualTo(1);
  }

  @Test
  void redisSeesALogoutAtOnceWhileTheAccountStaysCached() throws Exception {
    backend(redisUrl());
    register(REDIS_ONLY_TOKEN_ID);
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();

    unregister(REDIS_ONLY_TOKEN_ID);

    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isEmpty();
    assertThat(accountReads()).isEqualTo(1);
  }

  @Test
  void redisStillChecksTheAccountExists() throws Exception {
    backend(redisUrl());
    register(REDIS_ONLY_TOKEN_ID);
    server.delete("uid=user," + BASE);

    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isEmpty();
  }

  @Test
  void aNonZimbraTokenSkipsRegistrationInBothModes() throws Exception {
    assertThat(verifier.verify(token("1", "external"))).isPresent();

    backend("redis://127.0.0.1:" + RedisTestServer.closedPort());

    assertThat(verifier.verify(token("1", "external"))).isPresent();
    assertThat(verifier.isRevoked(token("1", "external"), false)).isFalse();
    assertThat(pools).allSatisfy(pool -> assertThat(pool.borrows).hasValue(0));
  }

  @Test
  void aRedisOutageIsAnUnavailableErrorNeverAnEmptyResult() throws Exception {
    backend("redis://127.0.0.1:" + RedisTestServer.closedPort());

    assertThatThrownBy(() -> verifier.verify(token(REDIS_ONLY_TOKEN_ID)))
        .isInstanceOf(TokenStoreUnavailableException.class);
    assertThatThrownBy(() -> verifier.isRevoked(token(REDIS_ONLY_TOKEN_ID), false))
        .isInstanceOf(TokenStoreUnavailableException.class);
  }

  @Test
  void aRedisTimeoutIsAnUnavailableError() throws Exception {
    backend(redisUrl());
    register(REDIS_ONLY_TOKEN_ID);
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();

    RedisTestServer.pause();
    try {
      assertThatThrownBy(() -> verifier.verify(token(REDIS_ONLY_TOKEN_ID)))
          .isInstanceOf(TokenStoreUnavailableException.class);
    } finally {
      RedisTestServer.unpause();
    }
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();
  }

  @Test
  void isRevokedFollowsTheRedisKey() throws Exception {
    backend(redisUrl());
    assertThat(registry.revalidatesCachedResults()).isTrue();
    register(REDIS_ONLY_TOKEN_ID);

    assertThat(verifier.isRevoked(token(REDIS_ONLY_TOKEN_ID), false)).isFalse();

    unregister(REDIS_ONLY_TOKEN_ID);

    assertThat(verifier.isRevoked(token(REDIS_ONLY_TOKEN_ID), false)).isTrue();
  }

  private void awaitBackgroundConfigReload() throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (cachedDirectory.cachedConfig().isEmpty() && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    Thread.sleep(100);
  }

  @Test
  void aCachedResultCheckReadsOnlyTheConfigInTheBackgroundWhenTheConfigAndTheAccountExpired()
      throws Exception {
    backend(redisUrl());
    register(REDIS_ONLY_TOKEN_ID);
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();
    nanos.addAndGet(TimeUnit.SECONDS.toNanos(901));
    counting.reset();
    masterCounting.reset();

    assertThat(verifier.isRevoked(token(REDIS_ONLY_TOKEN_ID), false)).isFalse();
    awaitBackgroundConfigReload();
    assertThat(counting.reads()).containsExactly("cn=config,cn=zimbra");
    assertThat(masterCounting.reads()).isEmpty();
  }

  @Test
  void aCachedResultCheckReadsOnlyTheConfigInTheBackgroundWhenOnlyTheConfigExpired()
      throws Exception {
    backend(redisUrl());
    register(REDIS_ONLY_TOKEN_ID);
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();
    nanos.addAndGet(TimeUnit.SECONDS.toNanos(600));
    cachedDirectory.reloadSessionAccount(ACCOUNT_ID);
    nanos.addAndGet(TimeUnit.SECONDS.toNanos(301));
    counting.reset();
    masterCounting.reset();

    assertThat(verifier.isRevoked(token(REDIS_ONLY_TOKEN_ID), false)).isFalse();
    awaitBackgroundConfigReload();
    assertThat(counting.reads()).containsExactly("cn=config,cn=zimbra");
    assertThat(masterCounting.reads()).isEmpty();
  }

  @Test
  void anUnknownSchemeAtRuntimeAnswersUnavailableWithOneErrorLog() throws Exception {
    backend(redisUrl());
    register(REDIS_ONLY_TOKEN_ID);
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();

    try (LogCapture log = new LogCapture()) {
      backend("memcached://cache:11211");
      for (int i = 0; i < 3; i++) {
        assertThatThrownBy(() -> verifier.verify(token(REDIS_ONLY_TOKEN_ID)))
            .isInstanceOf(TokenStoreUnavailableException.class)
            .hasMessageContaining("zimbraEphemeralBackendURL")
            .hasMessageContaining("memcached://cache:11211");
        assertThatThrownBy(() -> verifier.isRevoked(token(REDIS_ONLY_TOKEN_ID), false))
            .isInstanceOf(TokenStoreUnavailableException.class);
      }

      assertThat(log.lines()).filteredOn(line -> line.startsWith("ERROR")).hasSize(1);
      assertThat(verifier.verify(token("1", "external"))).isPresent();
    }
    assertThat(pools).singleElement().satisfies(pool -> assertThat(pool.closes).hasValue(1));

    backend("ldap://default");
    assertThat(verifier.verify(token(LDAP_ONLY_TOKEN_ID))).isPresent();
  }

  @Test
  void aMalformedRedisUrlAtRuntimeIsHandledLikeAnUnknownScheme() throws Exception {
    try (LogCapture log = new LogCapture()) {
      backend("redis://:6379");

      assertThatThrownBy(() -> verifier.verify(token(REDIS_ONLY_TOKEN_ID)))
          .isInstanceOf(TokenStoreUnavailableException.class);
      assertThatThrownBy(() -> verifier.verify(token(REDIS_ONLY_TOKEN_ID)))
          .isInstanceOf(TokenStoreUnavailableException.class);
      assertThat(log.lines()).filteredOn(line -> line.startsWith("ERROR")).hasSize(1);
    }
    assertThat(pools).isEmpty();
  }

  @Test
  void theStartupCheckRefusesAnUnknownSchemeNamingTheAttributeAndTheValue() throws Exception {
    EphemeralBackendCheck check = new EphemeralBackendCheck(cachedDirectory, registry);
    check.verify();
    backend("redis://" + "127.0.0.1:" + RedisTestServer.closedPort());
    nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
    check.verify();
    assertThat(pools).singleElement().satisfies(pool -> assertThat(pool.borrows).hasValue(0));
    backend("ldap://default");
    check.verify();

    backend("ssdb://cache:8888");

    assertThatThrownBy(check::verify)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("zimbraEphemeralBackendURL")
        .hasMessageContaining("ssdb://cache:8888");
  }

  @Test
  void theStartupCheckRefusesAMalformedRedisUrl() throws Exception {
    backend("redis://host:notaport");

    assertThatThrownBy(() -> new EphemeralBackendCheck(cachedDirectory, registry).verify())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("zimbraEphemeralBackendURL")
        .hasMessageContaining("redis://host:notaport");
  }

  @Test
  void aRuntimeUrlSwitchBuildsTheNewStoreAndClosesTheOldPool() throws Exception {
    backend(redisUrl());
    register(REDIS_ONLY_TOKEN_ID);
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();
    assertThat(pools).hasSize(1);

    backend(redisUrl(), "3", "250ms");

    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();
    assertThat(pools).hasSize(2);
    assertThat(pools.get(0).closes).hasValue(1);
    assertThat(pools.get(1).closes).hasValue(0);
    assertThat(pools.get(1).backend.poolSize()).isEqualTo(3);
    assertThat(pools.get(1).backend.maxWaitMillis()).isEqualTo(250);

    backend("ldap://default");

    assertThat(verifier.verify(token(LDAP_ONLY_TOKEN_ID))).isPresent();
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isEmpty();
    assertThat(pools.get(1).closes).hasValue(1);
  }

  @Test
  void aRefreshThatChangesNothingEffectiveKeepsThePool() throws Exception {
    backend(redisUrl());
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isEmpty();

    backend(redisUrl(), "0", "0");
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isEmpty();
    backend(redisUrl(), "junk", "junk");
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isEmpty();

    assertThat(pools).hasSize(1);
    assertThat(pools.get(0).closes).hasValue(0);
  }

  @Test
  void aTimeoutChangeAloneRebuildsThePool() throws Exception {
    backend(redisUrl(), null, "1s");
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isEmpty();

    backend(redisUrl(), null, "2s");
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isEmpty();

    assertThat(pools).hasSize(2);
    assertThat(pools.get(0).closes).hasValue(1);
  }

  @Test
  void switchingUnderConcurrentLoadLeaksNoPoolAndFailsNoRequest() throws Exception {
    backend(redisUrl());
    register(REDIS_ONLY_TOKEN_ID);
    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();
    String token = token(REDIS_ONLY_TOKEN_ID);
    AtomicBoolean running = new AtomicBoolean(true);
    ExecutorService executor = Executors.newFixedThreadPool(8);
    List<Future<Integer>> workers = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      workers.add(
          executor.submit(
              () -> {
                int done = 0;
                while (running.get()) {
                  assertThat(verifier.verify(token)).isPresent();
                  assertThat(verifier.isRevoked(token, false)).isFalse();
                  done++;
                }
                return done;
              }));
    }
    try {
      for (int i = 0; i < 60; i++) {
        backend(redisUrl(), Integer.toString(2 + i % 5), null);
        Thread.sleep(5);
      }
    } finally {
      running.set(false);
    }
    int total = 0;
    for (Future<Integer> worker : workers) {
      total += worker.get(30, TimeUnit.SECONDS);
    }
    executor.shutdown();
    registry.shutdown();

    assertThat(total).isPositive();
    assertThat(pools.size()).isGreaterThan(5);
    assertThat(pools).allSatisfy(pool -> assertThat(pool.closes).hasValue(1));
  }

  private static void setKey(String key) {
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.psetex(key, 600_000, "v");
    }
  }

  @Test
  void aCalendarResourceIsRegisteredUnderTheCalresourcePrefix() throws Exception {
    backend(redisUrl());
    server.modify(
        "uid=user," + BASE,
        new Modification(ModificationType.ADD, "objectClass", "zimbraCalendarResource"));
    setKey("ACCOUNT|" + ACCOUNT_ID + "|zimbraAuthTokens|" + REDIS_ONLY_TOKEN_ID);

    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isEmpty();
    assertThat(verifier.isRevoked(token(REDIS_ONLY_TOKEN_ID), true)).isTrue();

    unregister(REDIS_ONLY_TOKEN_ID);
    setKey("CALRESOURCE|" + ACCOUNT_ID + "|zimbraAuthTokens|" + REDIS_ONLY_TOKEN_ID);

    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();
    assertThat(verifier.isRevoked(token(REDIS_ONLY_TOKEN_ID), true)).isFalse();
    assertThat(verifier.isRevoked(token(REDIS_ONLY_TOKEN_ID), false)).isTrue();
  }

  @Test
  void anAccountIsRegisteredUnderTheUpperCaseAccountPrefixOnly() throws Exception {
    backend(redisUrl());
    setKey("account|" + ACCOUNT_ID + "|zimbraAuthTokens|" + REDIS_ONLY_TOKEN_ID);
    setKey("CALRESOURCE|" + ACCOUNT_ID + "|zimbraAuthTokens|" + REDIS_ONLY_TOKEN_ID);

    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isEmpty();

    setKey("ACCOUNT|" + ACCOUNT_ID + "|zimbraAuthTokens|" + REDIS_ONLY_TOKEN_ID);

    assertThat(verifier.verify(token(REDIS_ONLY_TOKEN_ID))).isPresent();
  }

  @Test
  void aStaleConfigEntryNeverSwapsTheStoreBackwards() throws Exception {
    org.assertj.core.api.Assertions.assertThat(verifier.verify(token(LDAP_ONLY_TOKEN_ID)))
        .isPresent();
    com.unboundid.ldap.sdk.Entry ldapEntry = cachedDirectory.config();
    backend(redisUrl());
    com.unboundid.ldap.sdk.Entry redisEntry = cachedDirectory.config();
    var account = cachedDirectory.accountById(ACCOUNT_ID).orElseThrow();
    var claims = new AuthTokenClaims(ACCOUNT_ID, NOW + 60_000, "zimbra", 5, false);
    assertThat(registry.authorize(redisEntry, account, claims)).isEmpty();
    assertThat(pools).hasSize(1);

    assertThat(registry.authorize(ldapEntry, account, claims)).isEmpty();
    assertThat(
            registry.authorize(
                ldapEntry,
                account,
                new AuthTokenClaims(ACCOUNT_ID, NOW + 60_000, "zimbra", 12345, false)))
        .isEmpty();

    assertThat(pools).hasSize(1);
    assertThat(pools.get(0).closes).hasValue(0);
  }

  @Test
  void theStartupCheckWarnsOnceWhenTheUrlIsNotVisibleAndKeepsRunningOnLdap() {
    try (LogCapture log = new LogCapture()) {
      new EphemeralBackendCheck(cachedDirectory, registry).verify();

      assertThat(log.lines())
          .filteredOn(line -> line.startsWith("WARN"))
          .singleElement()
          .asString()
          .contains("zimbraEphemeralBackendURL")
          .contains("not visible")
          .contains("ldap");
    }
    assertThat(verifier.verify(token(LDAP_ONLY_TOKEN_ID))).isPresent();
  }

  @Test
  void theStartupCheckDoesNotWarnWhenTheUrlIsPresent() throws Exception {
    backend("ldap://default");
    try (LogCapture log = new LogCapture()) {
      new EphemeralBackendCheck(cachedDirectory, registry).verify();

      assertThat(log.lines()).noneMatch(line -> line.startsWith("WARN"));
    }
  }

  @Test
  void theStartupCheckLogsTheRealReasonAndNotThe424Message() throws Exception {
    backend("ssdb://cache:8888");
    try (LogCapture log = new LogCapture()) {
      assertThatThrownBy(() -> new EphemeralBackendCheck(cachedDirectory, registry).verify())
          .isInstanceOf(IllegalStateException.class);

      assertThat(log.lines())
          .filteredOn(line -> line.startsWith("ERROR"))
          .singleElement()
          .asString()
          .contains("ssdb://cache:8888")
          .contains("refusing to start")
          .doesNotContain("424");
    }
  }

  @Test
  void ldapModeReadsTheGlobalConfigOnceForAVerificationEvenWithCachesOff() throws Exception {
    Ticker ticker = nanos::get;
    CachedDirectory uncached =
        new CachedDirectory(
            new LdapDirectory(counting.ldap(), masterCounting.ldap(), BASE),
            TestCacheSettings.of(0, ticker),
            ticker,
            LdapSettings.defaults());
    AuthTokenVerifier uncachedVerifier =
        new AuthTokenVerifier(
            uncached,
            Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC),
            new ConfiguredTokenRegistry(uncached, LdapSettings.defaults()));
    counting.reset();

    assertThat(uncachedVerifier.verify(token(LDAP_ONLY_TOKEN_ID))).isPresent();

    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(1);
  }
}
