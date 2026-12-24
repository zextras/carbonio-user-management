package com.zextras.carbonio.user_management.ldap;

import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.BASE;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.zextras.carbonio.user_management.auth.AuthTokenVerifier;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import com.zextras.carbonio.user_management.record.UserInfo;
import com.zextras.carbonio.user_management.record.UserMyself;
import com.zextras.carbonio.user_management.service.UserDirectory.UserEntry;
import com.zextras.carbonio.user_management.testsupport.CountingLdap;
import com.zextras.carbonio.user_management.testsupport.ZimbraLdap;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class LdapUserDirectoryTest {

  private static final String DOMAIN_ID = "d0000000-0000-0000-0000-000000000001";
  private static final String ALIAS_DOMAIN_ID = "d0000000-0000-0000-0000-000000000002";
  private static final String DEFAULT_COS_ID = "c0000000-0000-0000-0000-000000000000";
  private static final String DOMAIN_COS_ID = "c0000000-0000-0000-0000-000000000001";
  private static final String EXPLICIT_COS_ID = "c0000000-0000-0000-0000-000000000002";
  private static final String EXTERNAL_COS_ID = "c0000000-0000-0000-0000-000000000003";
  private static final String USER_ID = "a0000000-0000-0000-0000-000000000001";
  private static final String EXPLICIT_COS_USER_ID = "a0000000-0000-0000-0000-000000000002";
  private static final String GUEST_ID = "a0000000-0000-0000-0000-000000000003";
  private static final String SECOND_USER_ID = "a0000000-0000-0000-0000-000000000004";
  private static final String BARE_ID = "a0000000-0000-0000-0000-000000000005";
  private static final String ODD_ID = "a0000000-0000-0000-0000-000000000006";
  private static final String NO_DOMAIN_ID = "a0000000-0000-0000-0000-000000000007";

  @RegisterExtension
  final ZimbraLdap zimbra =
      ZimbraLdap.standard(
          "zimbraDefaultDomainName: example.com",
          "zimbraLocale: it",
          "zimbraSSLPrivateKey: not-for-user-management");
  private LdapUserDirectory directory;

  @BeforeEach
  void setUp() throws Exception {
    zimbra.server("mbox1.example.com", "zimbraLocale: fr");
    zimbra.domain(
        "example.com",
        DOMAIN_ID,
        "zimbraDomainDefaultCOSId: " + DOMAIN_COS_ID,
        "zimbraDomainDefaultExternalUserCOSId: " + EXTERNAL_COS_ID,
        "zimbraPublicServiceHostname: mail.example.com",
        "zimbraPublicServiceProtocol: https");
    zimbra.domain(
        "alias.example",
        ALIAS_DOMAIN_ID,
        "zimbraDomainType: alias",
        "zimbraDomainAliasTargetId: " + DOMAIN_ID);
    zimbra.cos("default", DEFAULT_COS_ID, "carbonioFeatureChatsEnabled: TRUE");
    zimbra.cos(
        "domaincos",
        DOMAIN_COS_ID,
        "carbonioFeatureFilesEnabled: TRUE",
        "carbonioFeatureTasksEnabled: TRUE",
        "carbonioFeatureMailsAppEnabled: FALSE",
        "carbonioWscMaxGroupMembers: 128",
        "zimbraPrefLocale: de");
    zimbra.cos("explicit", EXPLICIT_COS_ID, "carbonioFeatureFilesEnabled: FALSE");
    zimbra.cos("defaultExternal", EXTERNAL_COS_ID, "carbonioFeatureFilesEnabled: TRUE");
    zimbra.account(
        "user",
        USER_ID,
        "zimbraMailDeliveryAddress: user@example.com",
        "zimbraMailAlias: alias@example.com",
        "zimbraOldMailAddress: old@example.com",
        "displayName: User One",
        "zimbraAccountStatus: locked",
        "zimbraMailHost: mbox1.example.com",
        "carbonioFeatureTasksEnabled: FALSE",
        "carbonioWscMaxGroupMembers: 64",
        "zimbraIsAdminAccount: TRUE",
        "userPassword: not-for-user-management",
        "zimbraAuthTokens: 1234|1999999999999|26.3.0");
    zimbra.account(
        "explicit",
        EXPLICIT_COS_USER_ID,
        "zimbraMailDeliveryAddress: explicit@example.com",
        "zimbraCOSId: " + EXPLICIT_COS_ID,
        "zimbraPrefLocale: en-us");
    zimbra.account(
        "guest",
        GUEST_ID,
        "zimbraMailDeliveryAddress: guest@example.com",
        "zimbraIsExternalVirtualAccount: TRUE");
    zimbra.account("second", SECOND_USER_ID, "zimbraMailDeliveryAddress: second@example.com");
    zimbra.account("bare", BARE_ID);
    zimbra.account(
        "odd",
        ODD_ID,
        "zimbraMailDeliveryAddress: odd@example.com",
        "zimbraAccountStatus: not-a-status",
        "zimbraCOSId: " + EXPLICIT_COS_ID,
        "zimbraMailHost: missing-server.example.com",
        "carbonioFeaturefilesenabled: TRUE",
        "carbonioWscMaxGroupMembers: 10",
        "carbonioWscMaxGroupMembers: 20");

    directory = directoryOver(new LdapDirectory(zimbra.pool(2), BASE));
  }

  private static CachedDirectory cachedOver(LdapDirectory ldap) {
    Ticker ticker = Ticker.systemTicker();
    return new CachedDirectory(
        ldap, TestCacheSettings.of(900, ticker), ticker, LdapSettings.defaults());
  }

  private static LdapUserDirectory directoryOver(LdapDirectory ldap) {
    CachedDirectory cached = cachedOver(ldap);
    return new LdapUserDirectory(
        cached,
        new AccountResolver(cached),
        new AuthTokenVerifier(cached, Clock.systemUTC()),
        Clock.systemUTC());
  }

  private Optional<UserInfo> byId(String id) {
    return directory.byId(id).map(UserEntry::info);
  }

  private Optional<UserInfo> byEmail(String email) {
    return directory.byEmail(directory.normalizeEmail(email)).map(UserEntry::info);
  }

  @Nested
  class UserInfoMapping {

    @Test
    void mapsTheAccount() {
      UserInfo info = byId(USER_ID).orElseThrow();

      assertThat(info)
          .isEqualTo(
              new UserInfo(
                  USER_ID,
                  "user@example.com",
                  "User One",
                  "https://mail.example.com",
                  "LOCKED",
                  "INTERNAL",
                  DOMAIN_COS_ID,
                  DOMAIN_ID,
                  true));
    }

    @Test
    void explicitCosWinsOverTheDomainDefault() {
      UserInfo info = byId(EXPLICIT_COS_USER_ID).orElseThrow();

      assertThat(info.cosId()).isEqualTo(EXPLICIT_COS_ID);
      assertThat(info.fullName()).isEmpty();
      assertThat(info.status()).isEqualTo("ACTIVE");
      assertThat(info.isGlobalAdmin()).isFalse();
    }

    @Test
    void danglingExplicitCosIsReportedAsIs() throws Exception {
      zimbra.modify(
          "uid=explicit," + BASE,
          new Modification(ModificationType.REPLACE, "zimbraCOSId", "missing-cos"));

      assertThat(byId(EXPLICIT_COS_USER_ID).orElseThrow().cosId()).isEqualTo("missing-cos");
    }

    @Test
    void fallsBackToTheDefaultCosWhenTheDomainHasNone() throws Exception {
      zimbra.modify(
          "zimbraDomainName=example.com," + BASE,
          new Modification(ModificationType.DELETE, "zimbraDomainDefaultCOSId"));

      assertThat(byId(USER_ID).orElseThrow().cosId()).isEqualTo(DEFAULT_COS_ID);
    }

    @Test
    void guestsUseTheExternalCos() {
      UserInfo guest = byId(GUEST_ID).orElseThrow();

      assertThat(guest.type()).isEqualTo("GUEST");
      assertThat(guest.cosId()).isEqualTo(EXTERNAL_COS_ID);
    }

    @Test
    void domainNameIsUsedWithoutAPublicHostname() throws Exception {
      zimbra.modify(
          "zimbraDomainName=example.com," + BASE,
          new Modification(ModificationType.DELETE, "zimbraPublicServiceHostname"));

      assertThat(byId(USER_ID).orElseThrow().domain()).isEqualTo("example.com");
    }

    @Test
    void publicHostnameFallsBackToTheGlobalConfig() throws Exception {
      zimbra.modify(
          "zimbraDomainName=example.com," + BASE,
          new Modification(ModificationType.DELETE, "zimbraPublicServiceHostname"));
      zimbra.modify(
          "cn=config,cn=zimbra",
          new Modification(
              ModificationType.ADD, "zimbraPublicServiceHostname", "global.example.com"));

      assertThat(byId(USER_ID).orElseThrow().domain()).isEqualTo("https://global.example.com");
    }

    @Test
    void unknownIdIsEmpty() {
      assertThat(byId("nope")).isEmpty();
    }
  }

  @Nested
  class LookupByEmail {

    @Test
    void findsByPrimaryAliasAndOldAddressIgnoringCase() {
      assertThat(byEmail("user@example.com")).get().extracting(UserInfo::userId).isEqualTo(USER_ID);
      assertThat(byEmail("ALIAS@example.com"))
          .get()
          .extracting(UserInfo::userId)
          .isEqualTo(USER_ID);
      assertThat(byEmail("old@example.com")).get().extracting(UserInfo::userId).isEqualTo(USER_ID);
    }

    @Test
    void findsThroughAnAliasDomain() {
      assertThat(byEmail("user@alias.example"))
          .get()
          .extracting(UserInfo::userId)
          .isEqualTo(USER_ID);
    }

    @Test
    void addsTheDefaultDomainToALocalPart() {
      assertThat(byEmail("user")).get().extracting(UserInfo::userId).isEqualTo(USER_ID);
    }

    @Test
    void unknownAddressIsEmpty() {
      assertThat(byEmail("nobody@example.com")).isEmpty();
    }
  }

  @Test
  void batchReturnsOnlyExistingAccounts() {
    List<UserInfo> users =
        directory.byIds(List.of(USER_ID, "nope", GUEST_ID)).stream().map(UserEntry::info).toList();

    assertThat(users).extracting(UserInfo::userId).containsExactlyInAnyOrder(USER_ID, GUEST_ID);
  }

  @Nested
  class DirectoryReads {

    private CountingLdap counting;

    @BeforeEach
    void countReads() throws Exception {
      counting = zimbra.counting();
    }

    private List<String> reads() {
      return counting.reads();
    }

    private LdapDirectory countingLdap() throws Exception {
      return new LdapDirectory(counting.ldap(), BASE);
    }

    @Test
    void aBatchReadsEachDomainAndCosOnce() throws Exception {
      List<UserEntry> users =
          directoryOver(countingLdap())
              .byIds(List.of(USER_ID, SECOND_USER_ID, EXPLICIT_COS_USER_ID, GUEST_ID));

      assertThat(users).hasSize(4);
      assertThat(reads()).filteredOn(r -> r.contains("zimbraDomainName=")).hasSize(1);
      assertThat(reads()).filteredOn(r -> r.contains(DOMAIN_COS_ID)).hasSize(1);
      assertThat(reads()).hasSize(5);
    }

    @Test
    void theGlobalConfigIsReadOnlyWhenTheDomainDoesNotAnswer() throws Exception {
      directoryOver(countingLdap()).byIds(List.of(USER_ID, SECOND_USER_ID));

      assertThat(reads()).noneMatch(r -> r.equals(LdapDirectory.CONFIG_DN));
    }

    @Test
    void accountsAreReadWithOneProjectionHoldingOnlyTheAttributesUserManagementUses()
        throws Exception {
      LdapDirectory ldap = new LdapDirectory(zimbra.pool(1), BASE);

      Entry account = ldap.accountById(USER_ID).orElseThrow();

      assertThat(account.hasAttribute("displayName")).isTrue();
      assertThat(account.hasAttribute("carbonioWscMaxGroupMembers")).isTrue();
      assertThat(account.hasAttribute("zimbraAuthTokens")).isTrue();
      assertThat(account.hasAttribute("userPassword")).isFalse();
      assertThat(LdapDirectory.ACCOUNT_ATTRIBUTES)
          .containsAll(LdapDirectory.ACCOUNT_INFO_ATTRIBUTES)
          .containsAll(LdapDirectory.ACCOUNT_SESSION_ATTRIBUTES);
    }

    @Test
    void settingAttributesComeFromTheMailboxCatalog() {
      assertThat(UserMapper.SETTING_ATTRIBUTES)
          .contains("carbonioFeatureFilesEnabled", "carbonioWscMaxGroupMembers")
          .allMatch(
              name ->
                  name.startsWith(UserMapper.FEATURE_PREFIX)
                      || UserMapper.CAPABILITY_PREFIXES.stream().anyMatch(name::startsWith));
    }

    @Test
    void theGlobalConfigIsReadWithOnlyTheAttributesUserManagementUses() throws Exception {
      Entry config = new LdapDirectory(zimbra.pool(1), BASE).config();

      assertThat(config.hasAttribute("zimbraLocale")).isTrue();
      assertThat(config.hasAttribute("zimbraSSLPrivateKey")).isFalse();
    }
  }

  @Nested
  class Myself {

    private UserMyself myself(String id) throws Exception {
      CachedDirectory cached = cachedOver(ldap());
      return UserMapper.toUserMyself(
          new AccountResolver(cached)
              .resolve(CompactAccount.from(ldap().accountById(id).orElseThrow())),
          cached::serverByName);
    }

    private LdapDirectory ldap() throws Exception {
      return new LdapDirectory(zimbra.pool(1), BASE);
    }

    @Test
    void featuresAreTheEnabledOnesWithAccountOverridingCos() throws Exception {
      assertThat(myself(USER_ID).features()).containsExactly("carbonioFeatureFilesEnabled");
    }

    @Test
    void capabilitiesKeepRawValuesWithAccountOverridingCos() throws Exception {
      assertThat(myself(USER_ID).capabilities())
          .containsEntry("carbonioWscMaxGroupMembers", "64")
          .doesNotContainKey("carbonioFeatureFilesEnabled");
    }

    @Test
    void settingNamesAreSharedAcrossReads() throws Exception {
      UserMyself first = myself(USER_ID);
      UserMyself second = myself(USER_ID);

      String capability = key(first, "carbonioWscMaxGroupMembers");
      assertThat(capability).isSameAs(key(second, "carbonioWscMaxGroupMembers"));
      assertThat(capability)
          .isSameAs(
              UserMapper.SETTING_ATTRIBUTES.stream()
                  .filter("carbonioWscMaxGroupMembers"::equals)
                  .findFirst()
                  .orElseThrow());
      assertThat(first.features().getFirst()).isSameAs(second.features().getFirst());
    }

    private String key(UserMyself myself, String name) {
      return myself.capabilities().keySet().stream().filter(name::equals).findFirst().orElseThrow();
    }

    @Test
    void localeFollowsTheMailboxChain() throws Exception {
      assertThat(myself(USER_ID).locale()).isEqualTo("de");
      assertThat(myself(EXPLICIT_COS_USER_ID).locale()).isEqualTo("en_US");
      assertThat(myself(GUEST_ID).locale()).isEqualTo("it");

      zimbra.modify(
          "cn=domaincos," + BASE, new Modification(ModificationType.DELETE, "zimbraPrefLocale"));
      assertThat(myself(USER_ID).locale()).isEqualTo("fr");
    }
  }

  @Nested
  class UnusualAccounts {

    private UserInfo info(Entry entry) throws Exception {
      CachedDirectory cached = cachedOver(new LdapDirectory(zimbra.pool(1), BASE));
      return UserMapper.toUserInfo(new AccountResolver(cached).resolve(CompactAccount.from(entry)));
    }

    private UserMyself myself(Entry entry) throws Exception {
      CachedDirectory cached = cachedOver(new LdapDirectory(zimbra.pool(1), BASE));
      return UserMapper.toUserMyself(
          new AccountResolver(cached).resolve(CompactAccount.from(entry)), cached::serverByName);
    }

    private Entry stored(String id) throws Exception {
      return new LdapDirectory(zimbra.pool(1), BASE).accountById(id).orElseThrow();
    }

    @Test
    void anAccountOutsideAnyDomainHasAnEmptyDomain() throws Exception {
      Entry entry =
          new Entry("uid=nodomain,cn=admins,cn=zimbra", new Attribute("zimbraId", NO_DOMAIN_ID));

      assertThat(info(entry))
          .isEqualTo(
              new UserInfo(
                  NO_DOMAIN_ID,
                  "nodomain",
                  "",
                  "",
                  "ACTIVE",
                  "INTERNAL",
                  DEFAULT_COS_ID,
                  null,
                  false));
      assertThat(myself(entry).domain()).isEmpty();
      assertThat(myself(entry).domainId()).isNull();
    }

    @Test
    void anAccountWithoutAnAddressIsNamedFromItsDn() throws Exception {
      Entry entry = stored(BARE_ID);

      assertThat(myself(entry))
          .isEqualTo(
              new UserMyself(
                  BARE_ID,
                  "bare@root",
                  "",
                  "root",
                  "ACTIVE",
                  "INTERNAL",
                  DEFAULT_COS_ID,
                  null,
                  false,
                  "it",
                  List.of("carbonioFeatureChatsEnabled"),
                  Map.of()));
    }

    @Test
    void unusualValuesMapLikeMailbox() throws Exception {
      Entry entry = stored(ODD_ID);

      assertThat(info(entry).status()).isEqualTo("ACTIVE");
      UserMyself odd = myself(entry);
      assertThat(odd.features()).containsExactly("carbonioFeatureFilesEnabled");
      assertThat(odd.capabilities()).containsExactly(Map.entry("carbonioWscMaxGroupMembers", "10"));
      assertThat(odd.locale()).isEqualTo("it");
    }
  }

}
