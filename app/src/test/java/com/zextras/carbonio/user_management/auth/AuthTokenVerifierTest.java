package com.zextras.carbonio.user_management.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import com.zextras.carbonio.user_management.ldap.CachedDirectory;
import com.zextras.carbonio.user_management.ldap.CountingLdap;
import com.zextras.carbonio.user_management.ldap.LdapDirectory;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AuthTokenVerifierTest {

  private static final String BASE = "dc=root";
  private static final String ACCOUNT_ID = "11111111-2222-3333-4444-555555555555";
  private static final String KEY_HEX =
      "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
  private static final String OTHER_KEY_HEX =
      "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100";
  private static final long NOW = 1_800_000_000_000L;

  private InMemoryDirectoryServer server;
  private AuthTokenVerifier verifier;
  private CachedDirectory cachedDirectory;
  private CountingLdap counting;
  private CountingLdap masterCounting;
  private final AtomicLong nanos = new AtomicLong();

  private Optional<AuthTokenVerifier.VerifiedToken> verify(String token) {
    return verifier.verify(token);
  }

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
        "zimbraAuthTokens: 12345|" + (NOW + 3_600_000) + "|carbonio",
        "zimbraAuthTokenValidityValue: 2");
    counting = new CountingLdap(server.getConnectionPool(1));
    masterCounting = new CountingLdap(server.getConnectionPool(1));
    buildVerifier(900);
  }

  private void buildVerifier(long ttlSeconds) {
    LdapDirectory directory = new LdapDirectory(counting.ldap(), masterCounting.ldap(), BASE);
    Ticker ticker = () -> nanos.get();
    CachedDirectory cached =
        new CachedDirectory(directory, TestCacheSettings.of(ttlSeconds, ticker), ticker);
    cachedDirectory = cached;
    verifier =
        new AuthTokenVerifier(cached, Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC));
  }

  @AfterEach
  void tearDown() {
    server.shutDown(true);
  }

  @Test
  void acceptsAValidRegisteredToken() {
    var verified = verify(token("0", KEY_HEX, claims()));

    assertThat(verified).isPresent();
    assertThat(verified.get().account().entry().getAttributeValue("zimbraId"))
        .isEqualTo(ACCOUNT_ID);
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
  void rejectsAnUnregisteredToken() {
    Map<String, String> claims = claims();
    claims.put("tid", "54321");

    assertThat(verify(token("0", KEY_HEX, claims))).isEmpty();
  }

  @Test
  void externalTokensSkipRegistration() {
    Map<String, String> claims = claims();
    claims.put("tid", "54321");
    claims.put("type", "external");

    assertThat(verify(token("0", KEY_HEX, claims))).isPresent();
  }

  @Test
  void rejectsATokenOfAnOlderValidityValue() {
    Map<String, String> claims = claims();
    claims.put("vv", "1");

    assertThat(verify(token("0", KEY_HEX, claims))).isEmpty();
  }

  @Test
  void ignoresTheValidityValueWhenDisabled() throws Exception {
    server.modify(
        "cn=config,cn=zimbra",
        new Modification(ModificationType.REPLACE, "zimbraAuthTokenValidityValueEnabled", "FALSE"));
    Map<String, String> claims = claims();
    claims.put("vv", "1");

    assertThat(verify(token("0", KEY_HEX, claims))).isPresent();
  }

  @Test
  void rejectsTokensOfDeletedAccounts() throws Exception {
    server.delete("uid=user," + BASE);

    assertThat(verify(token("0", KEY_HEX, claims()))).isEmpty();
  }

  @Test
  void picksUpARotatedKeyImmediately() throws Exception {
    server.modify(
        "cn=config,cn=zimbra",
        new Modification(
            ModificationType.ADD, "zimbraAuthTokenKey", "1:1700000000000:" + OTHER_KEY_HEX));

    assertThat(verify(token("1", OTHER_KEY_HEX, claims()))).isPresent();
    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();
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
    nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
    server.modify(
        "cn=config,cn=zimbra",
        new Modification(
            ModificationType.ADD, "zimbraAuthTokenKey", "1:1700000000000:" + OTHER_KEY_HEX));

    assertThat(verify(token("1", OTHER_KEY_HEX, claims()))).isPresent();
    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(1);

    assertThat(verify(token("1", OTHER_KEY_HEX, claims()))).isPresent();
    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(1);
  }

  @Test
  void rejectsAKeyVersionStillUnknownAfterOneReload() {
    verify(token("0", KEY_HEX, claims()));
    counting.reset();
    nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));

    assertThat(verify(token("7", OTHER_KEY_HEX, claims()))).isEmpty();
    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(1);
  }

  @Test
  void doesNotReloadForANonNumericKeyVersion() {
    verify(token("0", KEY_HEX, claims()));
    counting.reset();
    nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));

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
    server.modify(
        "uid=user," + BASE,
        new Modification(
            ModificationType.ADD,
            "zimbraAuthTokens",
            tokenId + "|" + (NOW + 3_600_000) + "|carbonio"));
  }

  private void setValidityValue(String value) throws Exception {
    server.modify(
        "uid=user," + BASE,
        new Modification(ModificationType.REPLACE, "zimbraAuthTokenValidityValue", value));
  }

  @Test
  void readsTheAccountOnceForTwoRegisteredTokensOfTheSameUser() throws Exception {
    register("67890");

    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();
    assertThat(verify(token("0", KEY_HEX, claimsWith("67890", "2")))).isPresent();
    assertThat(accountReads()).isEqualTo(1);
  }

  @Test
  void reloadsOnceForATokenRegisteredAfterTheAccountWasCached() throws Exception {
    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();
    counting.reset();
    register("67890");
    String late = token("0", KEY_HEX, claimsWith("67890", "2"));

    assertThat(verify(late)).isPresent();
    assertThat(accountReads()).isEqualTo(1);
    assertThat(verify(late)).isPresent();
    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();
    assertThat(accountReads()).isEqualTo(1);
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
    server.delete("uid=user," + BASE);

    assertThat(verify(token("0", KEY_HEX, claimsWith("54321", "2")))).isEmpty();
    assertThat(verify(token("0", KEY_HEX, claims()))).isEmpty();
  }

  @Test
  void reloadsOnceForAHigherValidityValueAndAcceptsWhenLdapHasIt() throws Exception {
    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();
    counting.reset();
    setValidityValue("3");
    String higher = token("0", KEY_HEX, claimsWith("12345", "3"));

    assertThat(verify(higher)).isPresent();
    assertThat(accountReads()).isEqualTo(1);
    assertThat(verify(higher)).isPresent();
    assertThat(accountReads()).isEqualTo(1);
  }

  @Test
  void doesNotReloadAgainForTheSameHigherValueButDoesForAnEvenHigherOne() throws Exception {
    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();
    counting.reset();
    String higher = token("0", KEY_HEX, claimsWith("12345", "3"));

    assertThat(verify(higher)).isEmpty();
    assertThat(accountReads()).isEqualTo(1);
    assertThat(verify(higher)).isEmpty();
    assertThat(accountReads()).isEqualTo(1);

    setValidityValue("4");
    assertThat(verify(token("0", KEY_HEX, claimsWith("12345", "4")))).isPresent();
    assertThat(accountReads()).isEqualTo(2);
  }

  @Test
  void rejectsWithoutReloadWhenTheAccountValueIsHigherThanTheToken() {
    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();
    counting.reset();

    assertThat(verify(token("0", KEY_HEX, claimsWith("12345", "1")))).isEmpty();
    assertThat(accountReads()).isZero();
  }

  @Test
  void verifyingTheSameTokenAgainReadsTheCachedAccountNotLdap() {
    String token = token("0", KEY_HEX, claims());
    assertThat(verify(token)).isPresent();
    counting.reset();

    assertThat(verify(token)).isPresent();
    assertThat(accountReads()).isZero();
  }

  @Test
  void aTokenDeregisteredInLdapIsRejectedOnceTheCachedAccountIsRefreshed() throws Exception {
    String token = token("0", KEY_HEX, claims());
    assertThat(verify(token)).isPresent();
    server.modify(
        "uid=user," + BASE,
        new Modification(ModificationType.DELETE, "zimbraAuthTokens"),
        new Modification(
            ModificationType.ADD, "zimbraAuthTokens", "99|" + (NOW + 1) + "|carbonio"));

    assertThat(verify(token)).isPresent();
    nanos.addAndGet(TimeUnit.SECONDS.toNanos(901));

    assertThat(verify(token)).isEmpty();
  }

  @Test
  void readsTheAccountOnEveryCallWhenTheCacheIsDisabled() {
    buildVerifier(0);

    verify(token("0", KEY_HEX, claims()));
    verify(token("0", KEY_HEX, claims()));

    assertThat(accountReads()).isEqualTo(2);
  }

  @Test
  void aTokenRegisteredAfterTheAccountWasCachedIsReloadedFromTheMasterOnly() throws Exception {
    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();
    register("777");
    counting.reset();

    assertThat(verify(token("0", KEY_HEX, claimsWith("777", "2")))).isPresent();

    assertThat(masterCounting.reads("zimbraId=" + ACCOUNT_ID)).isEqualTo(1);
    assertThat(replicaAccountReads()).isZero();
  }

  @Test
  void aHigherValidityValueIsReloadedFromTheReplicaOnly() throws Exception {
    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();
    setValidityValue("3");
    counting.reset();

    assertThat(verify(token("0", KEY_HEX, claimsWith("12345", "3")))).isPresent();

    assertThat(replicaAccountReads()).isEqualTo(1);
    assertThat(masterCounting.reads("zimbraId=" + ACCOUNT_ID)).isZero();
  }

  @Test
  void usesTheAccountAnotherPathAlreadyLoaded() {
    cachedDirectory.accountById(ACCOUNT_ID);
    counting.reset();

    assertThat(verify(token("0", KEY_HEX, claims()))).isPresent();

    assertThat(accountReads()).isZero();
  }

  @Test
  void rereadsTheAccountAfterTheTtl() {
    verify(token("0", KEY_HEX, claims()));
    nanos.addAndGet(TimeUnit.SECONDS.toNanos(899));
    verify(token("0", KEY_HEX, claims()));
    assertThat(accountReads()).isEqualTo(1);

    nanos.addAndGet(TimeUnit.SECONDS.toNanos(2));
    verify(token("0", KEY_HEX, claims()));
    assertThat(accountReads()).isEqualTo(2);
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

  static String token(String version, String keyHex, Map<String, String> claims) {
    String data = hexData(claims);
    return version
        + "_"
        + AuthTokenVerifier.hmacHex(data, HexFormat.of().parseHex(keyHex))
        + "_"
        + data;
  }

  private static String hexData(Map<String, String> claims) {
    StringBuilder encoded = new StringBuilder();
    claims.forEach(
        (name, value) ->
            encoded
                .append(name)
                .append('=')
                .append(value.length())
                .append(':')
                .append(value)
                .append(';'));
    return HexFormat.of().formatHex(encoded.toString().getBytes(StandardCharsets.UTF_8));
  }
}
