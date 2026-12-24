// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.ACCOUNT_ID;
import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.BASE;
import static org.assertj.core.api.Assertions.assertThat;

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
import com.zextras.carbonio.user_management.testsupport.ZimbraLdap;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class MyselfExpiryTest {

  private static final long T0_MILLIS = 1_800_000_000_000L;
  private static final long TTL_SECONDS = 900;

  @RegisterExtension final ZimbraLdap zimbra = ZimbraLdap.standard(ZimbraLdap.AUTH_TOKEN_KEY);
  private final FakeTime time = new FakeTime();
  private LdapUserDirectory directory;
  private UserService service;
  private UserMyselfCache myselfCache;
  private CountingLdap counting;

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
    directory =
        new LdapUserDirectory(
            cached, new AccountResolver(cached), new AuthTokenVerifier(cached, clock), clock);
    myselfCache = new UserMyselfCache(TestCacheSettings.of(TTL_SECONDS, ticker), ticker, clock);
    service =
        new UserService(
            directory,
            new UserInfoCache(TestCacheSettings.of(TTL_SECONDS, ticker), ticker),
            myselfCache,
            LdapSettings.defaults());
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

  @Test
  void aMyselfBuiltFromAnAccountCachedByABatchExpiresWithThatAccount() {
    String token = token();
    directory.byIds(List.of(ACCOUNT_ID));
    advanceSeconds(890);

    assertThat(service.getUserMyself(token)).isPresent();

    advanceSeconds(9);
    assertThat(myselfCache.getByToken(token)).isPresent();
    advanceSeconds(2);
    assertThat(myselfCache.getByToken(token)).isEmpty();
  }

  @Test
  void aMyselfBuiltFromAFreshAccountLivesTheFullTtl() {
    String token = token();

    assertThat(service.getUserMyself(token)).isPresent();

    advanceSeconds(TTL_SECONDS - 1);
    assertThat(myselfCache.getByToken(token)).isPresent();
    advanceSeconds(2);
    assertThat(myselfCache.getByToken(token)).isEmpty();
  }

  @Test
  void aLoggedOutTokenKeepsBeingServedUntilItsMyselfEntryExpiresThenIsRejectedAndTheOtherStays()
      throws Exception {
    zimbra.modify(
        "uid=user," + BASE,
        new Modification(
            ModificationType.ADD,
            "zimbraAuthTokens",
            "67890|" + (T0_MILLIS + 7_200_000) + "|carbonio"));
    String loggedOut = token("12345");
    String other = token("67890");
    assertThat(service.getUserMyself(loggedOut)).isPresent();
    assertThat(service.getUserMyself(other)).isPresent();
    zimbra.modify(
        "uid=user," + BASE,
        new Modification(ModificationType.DELETE, "zimbraAuthTokens"),
        new Modification(
            ModificationType.ADD,
            "zimbraAuthTokens",
            "67890|" + (T0_MILLIS + 7_200_000) + "|carbonio"));

    advanceSeconds(TTL_SECONDS - 1);
    assertThat(service.getUserMyself(loggedOut)).isPresent();
    assertThat(service.getUserMyself(other)).isPresent();

    advanceSeconds(2);
    assertThat(service.getUserMyself(loggedOut)).isEmpty();
    assertThat(service.getUserMyself(other)).isPresent();
  }

  @Test
  void aSecondTokenOfTheSameUserIsServedWithoutAnotherAccountRead() throws Exception {
    zimbra.modify(
        "uid=user," + BASE,
        new Modification(
            ModificationType.ADD,
            "zimbraAuthTokens",
            "67890|" + (T0_MILLIS + 7_200_000) + "|carbonio"));
    String first = token("12345");
    String second = token("67890");

    assertThat(service.getUserMyself(first)).isPresent();
    long readsAfterFirst = counting.reads("zimbraId=" + ACCOUNT_ID);
    assertThat(service.getUserMyself(second)).isPresent();
    assertThat(service.getUserMyself(first)).isPresent();
    assertThat(service.getUserMyself(second)).isPresent();

    assertThat(readsAfterFirst).isEqualTo(1);
    assertThat(counting.reads("zimbraId=" + ACCOUNT_ID)).isEqualTo(1);
  }
}
