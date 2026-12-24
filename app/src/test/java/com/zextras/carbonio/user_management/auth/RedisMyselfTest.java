// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.ACCOUNT_ID;
import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.BASE;
import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.KEY_HEX;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.benmanes.caffeine.cache.Ticker;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import com.zextras.carbonio.user_management.cache.UserInfoCache;
import com.zextras.carbonio.user_management.cache.UserMyselfCache;
import com.zextras.carbonio.user_management.ldap.AccountResolver;
import com.zextras.carbonio.user_management.ldap.CachedDirectory;
import com.zextras.carbonio.user_management.ldap.LdapDirectory;
import com.zextras.carbonio.user_management.ldap.LdapSettings;
import com.zextras.carbonio.user_management.ldap.LdapUserDirectory;
import com.zextras.carbonio.user_management.service.UserService;
import com.zextras.carbonio.user_management.testsupport.AuthTokens;
import com.zextras.carbonio.user_management.testsupport.CountingLdap;
import com.zextras.carbonio.user_management.testsupport.FakeTime;
import com.zextras.carbonio.user_management.testsupport.Ports;
import com.zextras.carbonio.user_management.testsupport.RedisTestServer;
import com.zextras.carbonio.user_management.testsupport.ZimbraLdap;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import redis.clients.jedis.Jedis;

class RedisMyselfTest {

  private static final long T0_MILLIS = 1_800_000_000_000L;
  private static final long TTL_SECONDS = 900;

  @RegisterExtension final ZimbraLdap zimbra = ZimbraLdap.standard(ZimbraLdap.AUTH_TOKEN_KEY);
  private final FakeTime time = new FakeTime();
  private LdapUserDirectory directory;
  private UserService service;
  private UserMyselfCache myselfCache;
  private CountingLdap counting;
  private ConfiguredTokenRegistry registry;
  private AuthTokenVerifier verifier;
  private CachedDirectory cachedDirectory;

  private final Clock clock = time.clock();

  @BeforeEach
  void setUp() throws Exception {
    zimbra.account(
        "user",
        ACCOUNT_ID,
        "zimbraMailDeliveryAddress: user@example.com",
        "zimbraAuthTokens: 12345|" + (T0_MILLIS + 7_200_000) + "|carbonio",
        "zimbraAuthTokenValidityValue: 2");

    counting = zimbra.counting();
    Ticker ticker = time.ticker();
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
    RedisTestServer.flush();
  }

  private void useRedis(String url) throws Exception {
    zimbra.modify(
        "cn=config,cn=zimbra",
        new Modification(ModificationType.REPLACE, "zimbraEphemeralBackendURL", url));
    time.advanceNanos(TimeUnit.MILLISECONDS.toNanos(1));
    cachedDirectory.reloadConfig(cachedDirectory.now());
  }

  private static void setRegistered(String tokenId, boolean registered) {
    try (Jedis jedis = RedisTestServer.client()) {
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

    try (Jedis jedis = RedisTestServer.client()) {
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
    useRedis("redis://127.0.0.1:" + Ports.closedPort());

    assertThatThrownBy(() -> service.getUserMyself(token()))
        .isInstanceOf(TokenStoreUnavailableException.class);
  }

  @Test
  void ldapModeKeepsServingALoggedOutTokenFromTheCache() throws Exception {
    useRedis("ldap://default");
    String token = token();
    assertThat(service.getUserMyself(token)).isPresent();
    zimbra.modify(
        "uid=user," + BASE, new Modification(ModificationType.DELETE, "zimbraAuthTokens"));

    assertThat(service.getUserMyself(token)).isPresent();
    advanceSeconds(TTL_SECONDS + 1);
    assertThat(service.getUserMyself(token)).isEmpty();
  }

  @Test
  void aNonZimbraTokenIsNeverCheckedInRedis() throws Exception {
    useRedis("redis://127.0.0.1:" + Ports.closedPort());
    Map<String, String> claims = new LinkedHashMap<>();
    claims.put("id", ACCOUNT_ID);
    claims.put("exp", Long.toString(T0_MILLIS + 7_200_000));
    claims.put("type", "external");
    claims.put("tid", "5");
    String token = AuthTokens.token("0", KEY_HEX, claims);

    assertThat(service.getUserMyself(token)).isPresent();
    assertThat(service.getUserMyself(token)).isPresent();
  }

  @Test
  void aCalendarResourceIsRevalidatedUnderItsOwnPrefixWithoutAnyLdapRead() throws Exception {
    useRedis(RedisTestServer.url());
    zimbra.modify(
        "uid=user," + BASE,
        new Modification(ModificationType.ADD, "objectClass", "zimbraCalendarResource"));
    try (Jedis jedis = RedisTestServer.client()) {
      jedis.psetex("CALRESOURCE|" + ACCOUNT_ID + "|zimbraAuthTokens|12345", 600_000, "v");
    }
    String token = token();
    assertThat(service.getUserMyself(token)).isPresent();
    assertThat(myselfCache.isCalendarResource(token)).isTrue();
    zimbra.delete("uid=user," + BASE);
    cachedDirectory.reloadSessionAccount(ACCOUNT_ID);
    counting.reset();

    assertThat(service.getUserMyself(token)).isPresent();
    assertThat(service.getUserMyself(token)).isPresent();
    assertThat(counting.reads()).isEmpty();

    try (Jedis jedis = RedisTestServer.client()) {
      jedis.del("CALRESOURCE|" + ACCOUNT_ID + "|zimbraAuthTokens|12345");
    }

    assertThat(service.getUserMyself(token)).isEmpty();
  }

  private String token() {
    return token("12345");
  }

  private String token(String tokenId) {
    return AuthTokens.zimbra(ACCOUNT_ID, tokenId, T0_MILLIS + 7_200_000);
  }

  private void advanceSeconds(long seconds) {
    time.advanceNanos(TimeUnit.SECONDS.toNanos(seconds));
  }
}
