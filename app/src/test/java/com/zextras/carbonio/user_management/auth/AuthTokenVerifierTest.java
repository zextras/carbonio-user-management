package com.zextras.carbonio.user_management.auth;

import static com.zextras.carbonio.user_management.testsupport.AuthTokens.hexData;
import static com.zextras.carbonio.user_management.testsupport.AuthTokens.token;
import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.ACCOUNT_ID;
import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.BASE;
import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.KEY_HEX;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import com.zextras.carbonio.user_management.ldap.CachedDirectory;
import com.zextras.carbonio.user_management.ldap.LdapDirectory;
import com.zextras.carbonio.user_management.ldap.LdapSettings;
import com.zextras.carbonio.user_management.testsupport.CountingLdap;
import com.zextras.carbonio.user_management.testsupport.FakeTime;
import com.zextras.carbonio.user_management.testsupport.ZimbraLdap;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class AuthTokenVerifierTest {

  private static final String OTHER_KEY_HEX =
      "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100";
  private static final long NOW = 1_800_000_000_000L;

  @RegisterExtension final ZimbraLdap zimbra = ZimbraLdap.standard(ZimbraLdap.AUTH_TOKEN_KEY);
  private final FakeTime time = new FakeTime();
  private AuthTokenVerifier verifier;
  private CountingLdap counting;
  private CountingLdap masterCounting;

  private Optional<AuthTokenVerifier.VerifiedToken> verify(String token) {
    return verifier.verify(token);
  }

  @BeforeEach
  void setUp() throws Exception {
    zimbra.account(
        "user",
        ACCOUNT_ID,
        "zimbraMailDeliveryAddress: user@example.com",
        "zimbraAuthTokens: 12345|" + (NOW + 3_600_000) + "|carbonio",
        "zimbraAuthTokenValidityValue: 2");
    counting = zimbra.counting();
    masterCounting = zimbra.master();
    buildVerifier(900);
  }

  private void buildVerifier(long ttlSeconds) {
    LdapDirectory directory = new LdapDirectory(counting.ldap(), masterCounting.ldap(), BASE);
    Ticker ticker = time.ticker();
    CachedDirectory cached =
        new CachedDirectory(
            directory, TestCacheSettings.of(ttlSeconds, ticker), ticker, LdapSettings.defaults());
    verifier =
        new AuthTokenVerifier(cached, Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC));
  }

  @Test
  void acceptsAValidRegisteredToken() {
    var verified = verify(token("0", KEY_HEX, claims()));

    assertThat(verified).isPresent();
    assertThat(verified.get().account().account().id()).isEqualTo(ACCOUNT_ID);
    assertThat(verified.get().expiresAt()).isEqualTo(NOW + 60_000);
    assertThat(verified.get().anyAdmin()).isFalse();
  }

  @Test
  void reportsAdminTokens() {
    Map<String, String> claims = claims();
    claims.put("admin", "1");

    assertThat(verify(token("0", KEY_HEX, claims)).orElseThrow().anyAdmin()).isTrue();
  }

  @Test
  void rejectsATamperedSignature() {
    String valid = token("0", KEY_HEX, claims());
    String[] parts = valid.split("_", 3);
    Map<String, String> forged = claims();
    forged.put("id", "99999999-2222-3333-4444-555555555555");

    assertThat(verify(parts[0] + "_" + parts[1] + "_" + hexData(forged))).isEmpty();
    assertThat(verify(token("0", OTHER_KEY_HEX, claims()))).isEmpty();
  }

  @Test
  void rejectsMalformedTokens() {
    assertThat(verify("")).isEmpty();
    assertThat(verify("0_abc")).isEmpty();
    assertThat(verify("0_abc_zz")).isEmpty();
    assertThat(verify("x_" + "a".repeat(40) + "_00")).isEmpty();
  }

  @Test
  void rejectsAnExpiredToken() {
    Map<String, String> claims = claims();
    claims.put("exp", Long.toString(NOW - 1));

    assertThat(verify(token("0", KEY_HEX, claims))).isEmpty();
  }

  @Test
  void acceptsARegisteredTokenWhoseValidityValueIsLowerThanTheAccountOne() {
    Map<String, String> claims = claims();
    claims.put("vv", "1");

    assertThat(verify(token("0", KEY_HEX, claims))).isPresent();
  }

  @Test
  void rejectsTokensOfDeletedAccounts() throws Exception {
    zimbra.delete("uid=user," + BASE);

    assertThat(verify(token("0", KEY_HEX, claims()))).isEmpty();
  }

  @Test
  void readsTheGlobalConfigOnceForKnownKeyVersions() {
    verify(token("0", KEY_HEX, claims()));
    verify(token("0", KEY_HEX, claims()));

    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(1);
  }

  @Test
  void reloadsTheConfigOnceWhenTheKeyVersionIsUnknownThenSucceeds() throws Exception {
    verify(token("0", KEY_HEX, claims()));
    counting.reset();
    time.advanceNanos(TimeUnit.MILLISECONDS.toNanos(1));
    zimbra.modify(
        "cn=config,cn=zimbra",
        new Modification(
            ModificationType.ADD, "zimbraAuthTokenKey", "1:1700000000000:" + OTHER_KEY_HEX));

    assertThat(verify(token("1", OTHER_KEY_HEX, claims()))).isPresent();
    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(1);

    assertThat(verify(token("1", OTHER_KEY_HEX, claims()))).isPresent();
    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();
    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(1);
  }

  @Test
  void rejectsAKeyVersionStillUnknownAfterOneReload() {
    verify(token("0", KEY_HEX, claims()));
    counting.reset();
    time.advanceNanos(TimeUnit.MILLISECONDS.toNanos(1));

    assertThat(verify(token("7", OTHER_KEY_HEX, claims()))).isEmpty();
    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(1);
  }

  @Test
  void doesNotReloadForANonNumericKeyVersion() {
    verify(token("0", KEY_HEX, claims()));
    counting.reset();
    time.advanceNanos(TimeUnit.MILLISECONDS.toNanos(1));

    assertThat(verify("x_" + "a".repeat(40) + "_00")).isEmpty();
    assertThat(counting.reads("cn=config,cn=zimbra")).isZero();
  }

  private long accountReads() {
    return replicaAccountReads() + masterCounting.reads("zimbraId=" + ACCOUNT_ID);
  }

  private long replicaAccountReads() {
    return counting.reads("zimbraId=" + ACCOUNT_ID);
  }

  private Map<String, String> claimsWith(String tokenId, String validityValue) {
    Map<String, String> claims = claims();
    claims.put("tid", tokenId);
    claims.put("vv", validityValue);
    return claims;
  }

  private void register(String tokenId) throws Exception {
    zimbra.modify(
        "uid=user," + BASE,
        new Modification(
            ModificationType.ADD,
            "zimbraAuthTokens",
            tokenId + "|" + (NOW + 3_600_000) + "|carbonio"));
  }

  @Test
  void readsTheAccountOnceForTwoRegisteredTokensOfTheSameUser() throws Exception {
    register("67890");

    String first = token("0", KEY_HEX, claims());
    String second = token("0", KEY_HEX, claimsWith("67890", "2"));

    for (String token : new String[] {first, second, first, second, second, first}) {
      assertThat(verify(token)).isPresent();
    }
    assertThat(accountReads()).isEqualTo(1);
  }

  @Test
  void aThirdLoginWhileTheAccountIsCachedReloadsOnceFromTheMasterThenCostsNothing()
      throws Exception {
    String first = token("0", KEY_HEX, claims());
    String second = token("0", KEY_HEX, claimsWith("67890", "2"));
    register("67890");
    assertThat(verify(first)).isPresent();
    assertThat(verify(second)).isPresent();
    counting.reset();
    masterCounting.reset();
    register("24680");
    String third = token("0", KEY_HEX, claimsWith("24680", "2"));

    assertThat(verify(third)).isPresent();
    assertThat(masterCounting.reads("zimbraId=" + ACCOUNT_ID)).isEqualTo(1);
    assertThat(replicaAccountReads()).isZero();

    for (String token : new String[] {first, second, third, third, second, first}) {
      assertThat(verify(token)).isPresent();
    }
    assertThat(accountReads()).isEqualTo(1);
  }

  @Test
  void aLoggedOutTokenIsRejectedOnceTheAccountEntryRefreshesWhileTheOtherTokenStaysValid()
      throws Exception {
    register("67890");
    String loggedOut = token("0", KEY_HEX, claims());
    String other = token("0", KEY_HEX, claimsWith("67890", "2"));
    assertThat(verify(loggedOut)).isPresent();
    assertThat(verify(other)).isPresent();
    zimbra.modify(
        "uid=user," + BASE,
        new Modification(ModificationType.DELETE, "zimbraAuthTokens"),
        new Modification(
            ModificationType.ADD, "zimbraAuthTokens", "67890|" + (NOW + 3_600_000) + "|carbonio"));

    assertThat(verify(loggedOut)).isPresent();
    assertThat(verify(other)).isPresent();
    time.advanceNanos(TimeUnit.SECONDS.toNanos(901));

    assertThat(verify(loggedOut)).isEmpty();
    assertThat(verify(other)).isPresent();
  }

  @Test
  void reloadsOnEveryCallForATokenRegisteredNowhere() {
    String unknown = token("0", KEY_HEX, claimsWith("54321", "2"));

    assertThat(verify(unknown)).isEmpty();
    assertThat(accountReads()).isEqualTo(2);
    assertThat(verify(unknown)).isEmpty();
    assertThat(accountReads()).isEqualTo(3);
  }

  @Test
  void invalidatesTheCachedAccountWhenTheReloadFindsNone() throws Exception {
    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();
    zimbra.delete("uid=user," + BASE);

    assertThat(verify(token("0", KEY_HEX, claimsWith("54321", "2")))).isEmpty();
    assertThat(verify(token("0", KEY_HEX, claims()))).isEmpty();
  }

  private static Map<String, String> claims() {
    Map<String, String> claims = new LinkedHashMap<>();
    claims.put("id", ACCOUNT_ID);
    claims.put("exp", Long.toString(NOW + 60_000));
    claims.put("type", "zimbra");
    claims.put("tid", "12345");
    claims.put("vv", "2");
    claims.put("version", "carbonio");
    return claims;
  }
}
