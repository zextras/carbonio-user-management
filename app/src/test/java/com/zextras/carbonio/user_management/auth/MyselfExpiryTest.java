// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import com.zextras.carbonio.user_management.cache.UserInfoCache;
import com.zextras.carbonio.user_management.cache.UserMyselfCache;
import com.zextras.carbonio.user_management.ldap.AccountResolver;
import com.zextras.carbonio.user_management.ldap.CachedDirectory;
import com.zextras.carbonio.user_management.ldap.LdapDirectory;
import com.zextras.carbonio.user_management.ldap.LdapUserDirectory;
import com.zextras.carbonio.user_management.service.UserService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MyselfExpiryTest {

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

    Ticker ticker = nanos::get;
    CachedDirectory cached =
        new CachedDirectory(
            new LdapDirectory(server.getConnectionPool(1), BASE),
            TestCacheSettings.of(TTL_SECONDS, ticker),
            ticker);
    directory =
        new LdapUserDirectory(
            cached, new AccountResolver(cached), new AuthTokenVerifier(cached, clock), clock);
    myselfCache = new UserMyselfCache(TestCacheSettings.of(TTL_SECONDS, ticker), ticker, clock);
    service =
        new UserService(
            directory,
            new UserInfoCache(TestCacheSettings.of(TTL_SECONDS, ticker), ticker),
            myselfCache);
  }

  @AfterEach
  void tearDown() {
    server.shutDown(true);
  }

  private String token() {
    Map<String, String> claims = new LinkedHashMap<>();
    claims.put("id", ACCOUNT_ID);
    claims.put("exp", Long.toString(T0_MILLIS + 7_200_000));
    claims.put("type", "zimbra");
    claims.put("tid", "12345");
    claims.put("vv", "2");
    claims.put("version", "carbonio");
    return AuthTokenVerifierTest.token("0", KEY_HEX, claims);
  }

  private void advanceSeconds(long seconds) {
    nanos.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
  }

  @Test
  void aMyselfBuiltFromAnAccountCachedByABatchExpiresWithThatAccount() {
    String token = token();
    directory.byIds(List.of(ACCOUNT_ID));
    advanceSeconds(890);

    assertThat(service.getUserMyself(token, false)).isPresent();

    advanceSeconds(9);
    assertThat(myselfCache.getByToken(token)).isPresent();
    advanceSeconds(2);
    assertThat(myselfCache.getByToken(token)).isEmpty();
  }

  @Test
  void aMyselfBuiltFromAFreshAccountLivesTheFullTtl() {
    String token = token();

    assertThat(service.getUserMyself(token, false)).isPresent();

    advanceSeconds(TTL_SECONDS - 1);
    assertThat(myselfCache.getByToken(token)).isPresent();
    advanceSeconds(2);
    assertThat(myselfCache.getByToken(token)).isEmpty();
  }
}
