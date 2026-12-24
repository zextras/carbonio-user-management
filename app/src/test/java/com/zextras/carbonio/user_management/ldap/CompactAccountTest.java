// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.ldap;

import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.BASE;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.auth.AuthTokenVerifier;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import com.zextras.carbonio.user_management.service.UserDirectory.UserEntry;
import com.zextras.carbonio.user_management.testsupport.ZimbraLdap;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class CompactAccountTest {

  private static final String DOMAIN_ID = "d0000000-0000-0000-0000-000000000001";
  private static final String ALIAS_DOMAIN_ID = "d0000000-0000-0000-0000-000000000002";
  private static final String DEFAULT_COS_ID = "c0000000-0000-0000-0000-000000000000";
  private static final String DOMAIN_COS_ID = "c0000000-0000-0000-0000-000000000001";
  private static final String EXPLICIT_COS_ID = "c0000000-0000-0000-0000-000000000002";
  private static final String EXTERNAL_COS_ID = "c0000000-0000-0000-0000-000000000003";

  private static final String FULL = "a0000000-0000-0000-0000-000000000001";
  private static final String BARE = "a0000000-0000-0000-0000-000000000002";
  private static final String GUEST = "a0000000-0000-0000-0000-000000000003";
  private static final String SERVER_LOCALE = "a0000000-0000-0000-0000-000000000004";
  private static final String ODD = "a0000000-0000-0000-0000-000000000005";
  private static final String TOKENS = "a0000000-0000-0000-0000-000000000006";
  private static final String NO_DOMAIN = "a0000000-0000-0000-0000-000000000007";
  private static final List<String> ALL =
      List.of(FULL, BARE, GUEST, SERVER_LOCALE, ODD, TOKENS, NO_DOMAIN);

  @RegisterExtension
  final ZimbraLdap zimbra =
      ZimbraLdap.standard(
          "zimbraDefaultDomainName: example.com",
          "zimbraLocale: it",
          "zimbraPublicServiceHostname: global.example.com");
  private LdapDirectory ldap;
  private CachedDirectory cached;
  private AccountResolver resolver;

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
        "full",
        FULL,
        "zimbraMailDeliveryAddress: full@example.com",
        "zimbraMailAlias: alias-one@example.com",
        "zimbraMailAlias: Alias-Two@example.com",
        "zimbraOldMailAddress: old-one@example.com",
        "zimbraOldMailAddress: old-two@example.com",
        "displayName: Full User",
        "zimbraAccountStatus: locked",
        "zimbraMailHost: mbox1.example.com",
        "zimbraCOSId: " + EXPLICIT_COS_ID,
        "zimbraPrefLocale: en-us",
        "zimbraLocale: es",
        "zimbraIsAdminAccount: TRUE",
        "carbonioFeatureTasksEnabled: FALSE",
        "carbonioFeatureChatsEnabled: TRUE",
        "carbonioWscMaxGroupMembers: 64",
        "zimbraAuthTokenValidityValue: 7",
        "zimbraAuthTokens: 11|1999999999999|26.3.0",
        "zimbraAuthTokens: 22|1999999999999|26.3.0",
        "zimbraAuthTokens: 2147483646|1999999999999|26.3.0",
        "zimbraAuthTokens: 5|1999999999999|26.3.0",
        "zimbraAuthTokens: 3|1999999999999|26.3.0");
    zimbra.account("bare", BARE);
    zimbra.account(
        "guest",
        GUEST,
        "zimbraMailDeliveryAddress: guest@example.com",
        "zimbraIsExternalVirtualAccount: true");
    zimbra.account(
        "serverlocale",
        SERVER_LOCALE,
        "zimbraMailDeliveryAddress: serverlocale@example.com",
        "zimbraMailHost: mbox1.example.com");
    zimbra.account(
        "odd",
        ODD,
        "zimbraMailDeliveryAddress: odd@example.com",
        "zimbraAccountStatus: not-a-status",
        "zimbraCOSId: dangling-cos",
        "zimbraMailHost: missing-server.example.com",
        "zimbraAuthTokenValidityValue: not-a-number",
        "zimbraIsAdminAccount: false",
        "CarbonioFeatureFilesEnabled: TRUE",
        "carbonioWscSomethingMultiValued: first",
        "carbonioWscSomethingMultiValued: second");
    zimbra.account(
        "tokens",
        TOKENS,
        "zimbraMailDeliveryAddress: tokens@example.com",
        "zimbraAuthTokens: 100|1999999999999|26.3.0",
        "zimbraAuthTokens: 007|1999999999999|26.3.0",
        "zimbraAuthTokens: +5|1999999999999|26.3.0",
        "zimbraAuthTokens: |1999999999999|26.3.0",
        "zimbraAuthTokens: abc|1999999999999|26.3.0",
        "zimbraAuthTokens: -1|1999999999999|26.3.0",
        "zimbraAuthTokens: 2147483647|1999999999999|26.3.0",
        "zimbraAuthTokens: 99999999999999999999|1999999999999|26.3.0",
        "zimbraAuthTokens: 4200",
        "zimbraAuthTokens: 4200|only-a-bar");

    ldap = new LdapDirectory(zimbra.pool(2), BASE);
    Ticker ticker = Ticker.systemTicker();
    cached =
        new CachedDirectory(
            ldap, TestCacheSettings.of(900, ticker), ticker, LdapSettings.defaults());
    resolver = new AccountResolver(cached);
  }

  private Entry entry(String id) {
    if (NO_DOMAIN.equals(id)) {
      return new Entry("uid=nodomain,cn=admins,cn=zimbra", new Attribute("zimbraId", id));
    }
    return ldap.accountById(id).orElseThrow();
  }

  @Test
  void theUserInfoOfTheCompactRecordIsTheOneOfTheFullEntry() {
    for (String id : ALL) {
      Entry entry = entry(id);

      assertThat(UserMapper.toUserInfo(resolver.resolve(CompactAccount.from(entry))))
          .as(id)
          .isEqualTo(new LegacyEntryMapper(entry, cached).userInfo());
    }
  }

  @Test
  void theMyselfOfTheCompactRecordIsTheOneOfTheFullEntry() {
    for (String id : ALL) {
      Entry entry = entry(id);

      assertThat(
              UserMapper.toUserMyself(
                  resolver.resolve(CompactAccount.from(entry)), cached::serverByName))
          .as(id)
          .isEqualTo(new LegacyEntryMapper(entry, cached).myself());
    }
  }

  @Test
  void aliasesOldAddressesAndTheAddressIndexAreTheOnesOfTheFullEntry() {
    for (String id : ALL) {
      Entry entry = entry(id);
      CompactAccount account = CompactAccount.from(entry);
      LegacyEntryMapper legacy = new LegacyEntryMapper(entry, cached);

      assertThat(List.of(account.addresses())).as(id).isEqualTo(legacy.aliasesAndOldAddresses());
      List<String> indexed = new ArrayList<>();
      indexed.add(account.name());
      indexed.addAll(List.of(account.addresses()));
      assertThat(indexed).as(id).isEqualTo(legacy.indexedAddresses());
    }
    assertThat(List.of(CompactAccount.from(entry(FULL)).addresses()))
        .containsExactlyInAnyOrder(
            "alias-one@example.com",
            "Alias-Two@example.com",
            "old-one@example.com",
            "old-two@example.com");
  }

  @Test
  void theRegistrationFollowsTheFullEntry() {
    List<Integer> probes =
        List.of(11, 22, 2147483646, 5, 3, 4, 100, 7, -1, 2147483647, 0, 4200, 99999);
    for (String id : ALL) {
      Entry entry = entry(id);
      CompactAccount account = CompactAccount.from(entry);
      LegacyEntryMapper legacy = new LegacyEntryMapper(entry, cached);

      for (int probe : probes) {
        assertThat(account.isRegistered(probe))
            .as(id + " token " + probe)
            .isEqualTo(legacy.isRegistered(Integer.toString(probe)));
      }
    }
    CompactAccount tokens = CompactAccount.from(entry(TOKENS));
    assertThat(tokens.isRegistered(100)).isTrue();
    assertThat(tokens.isRegistered(-1)).isTrue();
    assertThat(tokens.isRegistered(2147483647)).isTrue();
    assertThat(tokens.isRegistered(7)).isFalse();
    assertThat(tokens.isRegistered(5)).isFalse();
    assertThat(tokens.isRegistered(4200)).isTrue();
  }

  @Test
  void anAliasDomainAddressAnswersTheInfoOfItsTargetAccount() {
    LdapUserDirectory directory =
        new LdapUserDirectory(
            cached, resolver, new AuthTokenVerifier(cached, Clock.systemUTC()), Clock.systemUTC());

    UserEntry viaAlias = directory.byEmail("full@alias.example").orElseThrow();

    assertThat(viaAlias.info()).isEqualTo(new LegacyEntryMapper(entry(FULL), cached).userInfo());
    assertThat(viaAlias.aliases())
        .isEqualTo(new LegacyEntryMapper(entry(FULL), cached).aliasesAndOldAddresses());
  }

  @Test
  void settingsArePresentOnlyWhenTheAccountSetsThemAndKeepTheCatalogStrings() {
    CompactAccount full = CompactAccount.from(entry(FULL));
    CompactAccount bare = CompactAccount.from(entry(BARE));

    assertThat(bare.settingNames()).isEmpty();
    assertThat(bare.settingValues()).isEmpty();
    assertThat(bare.addresses()).isEmpty();
    assertThat(bare.tokenIds()).isEmpty();
    assertThat(Map.of(full.settingNames()[0], full.settingValues()[0])).hasSize(1);
    assertThat(List.of(full.settingNames()))
        .containsExactlyInAnyOrder(
            "carbonioFeatureTasksEnabled",
            "carbonioFeatureChatsEnabled",
            "carbonioWscMaxGroupMembers");
    for (String name : full.settingNames()) {
      assertThat(name)
          .isSameAs(
              UserMapper.SETTING_ATTRIBUTES.stream()
                  .filter(name::equals)
                  .findFirst()
                  .orElseThrow());
    }
  }

  @Test
  void theReferencesSharedByManyUsersAreOneInstance() throws Exception {
    zimbra.account(
        "twin-one",
        "a0000000-0000-0000-0000-0000000000a1",
        "zimbraMailDeliveryAddress: twin-one@example.com",
        "zimbraMailHost: mbox1.example.com",
        "zimbraCOSId: " + EXPLICIT_COS_ID,
        "zimbraPrefLocale: en-us");
    zimbra.account(
        "twin-two",
        "a0000000-0000-0000-0000-0000000000a2",
        "zimbraMailDeliveryAddress: twin-two@example.com",
        "zimbraMailHost: mbox1.example.com",
        "zimbraCOSId: " + EXPLICIT_COS_ID,
        "zimbraPrefLocale: en-us");

    CompactAccount one = CompactAccount.from(entry("a0000000-0000-0000-0000-0000000000a1"));
    CompactAccount two = CompactAccount.from(entry("a0000000-0000-0000-0000-0000000000a2"));

    assertThat(one.domainName()).isSameAs(two.domainName());
    assertThat(one.mailHost()).isSameAs(two.mailHost());
    assertThat(one.cosId()).isSameAs(two.cosId());
    assertThat(one.prefLocale()).isSameAs(two.prefLocale());
    assertThat(one.status()).isSameAs(two.status());
  }
}
