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

class RedisMyselfTest {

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
            new LdapDirectory(counting.ldap(), BASE),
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

  private void useRedis(String url) throws Exception {
    server.modify(
        "cn=config,cn=zimbra",
        new Modification(ModificationType.REPLACE, "zimbraEphemeralBackendURL", url));
    nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
    cachedDirectory.reloadConfig(cachedDirectory.now());
  }

  private static void setRegistered(String tokenId, boolean registered) {
    try (Jedis jedis = RedisTestServer.connect()) {
      String key = RedisTokenRegistry.key(false, ACCOUNT_ID, Integer.parseInt(tokenId));
      if (registered) {
        jedis.psetex(key, 600_000, "v");
      } else {
        jedis.del(key);
      }
    }
  }

  @Test
  void aLoggedOutTokenGets401AtOnceDespiteACachedMyself() throws Exception {
    useRedis(RedisTestServer.url());
    setRegistered("12345", true);
    String token = token();
    assertThat(service.getUserMyself(token)).isPresent();
    assertThat(service.getUserMyself(token)).isPresent();
    assertThat(myselfCache.getByToken(token)).isPresent();

    setRegistered("12345", false);

    assertThat(service.getUserMyself(token)).isEmpty();
    assertThat(myselfCache.getByToken(token)).isEmpty();
    assertThat(service.getUserMyself(token)).isEmpty();
  }

  @Test
  void everyCachedHitDoesTheRedisGet() throws Exception {
    useRedis(RedisTestServer.url());
    setRegistered("12345", true);
    String token = token();
    service.getUserMyself(token);
    long accountReads = counting.reads("zimbraId=" + ACCOUNT_ID);

    try (Jedis jedis = RedisTestServer.connect()) {
      long before = commands(jedis);
      for (int i = 0; i < 5; i++) {
        assertThat(service.getUserMyself(token)).isPresent();
      }
      assertThat(commands(jedis) - before).isGreaterThanOrEqualTo(5);
    }
    assertThat(counting.reads("zimbraId=" + ACCOUNT_ID)).isEqualTo(accountReads);
  }

  private static long commands(Jedis jedis) {
    String stats = jedis.info("commandstats");
    for (String line : stats.split("\r?\n")) {
      if (line.startsWith("cmdstat_get:")) {
        return Long.parseLong(line.substring(line.indexOf("calls=") + 6, line.indexOf(',')));
      }
    }
    return 0;
  }

  @Test
  void aRegisteredTokenOfAnotherSessionKeepsWorking() throws Exception {
    useRedis(RedisTestServer.url());
    setRegistered("12345", true);
    setRegistered("999", true);
    assertThat(service.getUserMyself(token("12345"))).isPresent();

    setRegistered("12345", false);

    assertThat(service.getUserMyself(token("999"))).isPresent();
    assertThat(service.getUserMyself(token("12345"))).isEmpty();
  }

  @Test
  void aRedisOutageOnACachedHitIsAnUnavailableError() throws Exception {
    useRedis(RedisTestServer.url());
    setRegistered("12345", true);
    String token = token();
    assertThat(service.getUserMyself(token)).isPresent();

    RedisTestServer.pause();
    try {
      assertThatThrownBy(() -> service.getUserMyself(token))
          .isInstanceOf(TokenStoreUnavailableException.class);
    } finally {
      RedisTestServer.unpause();
    }
    assertThat(service.getUserMyself(token)).isPresent();
  }

  @Test
  void aRedisOutageOnAColdTokenIsAnUnavailableErrorNever401() throws Exception {
    useRedis("redis://127.0.0.1:" + RedisTestServer.closedPort());

    assertThatThrownBy(() -> service.getUserMyself(token()))
        .isInstanceOf(TokenStoreUnavailableException.class);
  }

  @Test
  void ldapModeKeepsServingALoggedOutTokenFromTheCache() throws Exception {
    useRedis("ldap://default");
    String token = token();
    assertThat(service.getUserMyself(token)).isPresent();
    server.modify(
        "uid=user," + BASE, new Modification(ModificationType.DELETE, "zimbraAuthTokens"));

    assertThat(service.getUserMyself(token)).isPresent();
    advanceSeconds(TTL_SECONDS + 1);
    assertThat(service.getUserMyself(token)).isEmpty();
  }

  @Test
  void aNonZimbraTokenIsNeverCheckedInRedis() throws Exception {
    useRedis("redis://127.0.0.1:" + RedisTestServer.closedPort());
    Map<String, String> claims = new LinkedHashMap<>();
    claims.put("id", ACCOUNT_ID);
    claims.put("exp", Long.toString(T0_MILLIS + 7_200_000));
    claims.put("type", "external");
    claims.put("tid", "5");
    String token = AuthTokenVerifierTest.token("0", KEY_HEX, claims);

    assertThat(service.getUserMyself(token)).isPresent();
    assertThat(service.getUserMyself(token)).isPresent();
  }

  @Test
  void aCalendarResourceIsRevalidatedUnderItsOwnPrefixWithoutAnyLdapRead() throws Exception {
    useRedis(RedisTestServer.url());
    server.modify(
        "uid=user," + BASE,
        new Modification(ModificationType.ADD, "objectClass", "zimbraCalendarResource"));
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.psetex("CALRESOURCE|" + ACCOUNT_ID + "|zimbraAuthTokens|12345", 600_000, "v");
    }
    String token = token();
    assertThat(service.getUserMyself(token)).isPresent();
    assertThat(myselfCache.isCalendarResource(token)).isTrue();
    server.delete("uid=user," + BASE);
    cachedDirectory.reloadSessionAccount(ACCOUNT_ID);
    counting.reset();

    assertThat(service.getUserMyself(token)).isPresent();
    assertThat(service.getUserMyself(token)).isPresent();
    assertThat(counting.reads()).isEmpty();

    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.del("CALRESOURCE|" + ACCOUNT_ID + "|zimbraAuthTokens|12345");
    }

    assertThat(service.getUserMyself(token)).isEmpty();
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
