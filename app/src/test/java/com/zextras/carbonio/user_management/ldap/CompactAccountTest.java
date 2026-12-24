// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;

import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldif.LDIFException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CompactAccountTest {

  private static Entry account(String uid, String... attributes) {
    List<String> lines = new ArrayList<>();
    lines.add("dn: uid=" + uid + ",dc=example,dc=com");
    lines.add("objectClass: zimbraAccount");
    lines.add("zimbraId: a0000000-0000-0000-0000-000000000001");
    lines.addAll(List.of(attributes));
    try {
      return new Entry(lines.toArray(String[]::new));
    } catch (LDIFException e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void theAddressesAreThePrimaryTheAliasesAndTheOldAddresses() {
    CompactAccount account =
        CompactAccount.from(
            account(
                "full",
                "zimbraMailDeliveryAddress: full@example.com",
                "zimbraMailAlias: alias-one@example.com",
                "zimbraMailAlias: Alias-Two@example.com",
                "zimbraOldMailAddress: old-one@example.com",
                "zimbraOldMailAddress: old-two@example.com"));

    assertThat(account.name()).isEqualTo("full@example.com");
    assertThat(List.of(account.addresses()))
        .containsExactlyInAnyOrder(
            "alias-one@example.com",
            "Alias-Two@example.com",
            "old-one@example.com",
            "old-two@example.com");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '#',
      value = {
        "100|1999999999999|26.3.0#100#true",
        "007|1999999999999|26.3.0#7#false",
        "+5|1999999999999|26.3.0#5#false",
        "|1999999999999|26.3.0#0#false",
        "abc|1999999999999|26.3.0#0#false",
        "-1|1999999999999|26.3.0#-1#true",
        "2147483647|1999999999999|26.3.0#2147483647#true",
        "99999999999999999999|1999999999999|26.3.0#-1#false",
        "4200#4200#false",
        "4200|only-a-bar#4200#true"
      })
  void theRegistrationFollowsTheTokenIdsLikeMailbox(
      String value, long tokenId, boolean registered) {
    CompactAccount account =
        CompactAccount.from(
            account(
                "tokens",
                "zimbraMailDeliveryAddress: tokens@example.com",
                "zimbraAuthTokens: " + value));

    assertThat(account.isRegistered(tokenId)).isEqualTo(registered);
  }

  @Test
  void settingsArePresentOnlyWhenSetAndSharedValuesAreOneInstance() {
    CompactAccount bare = CompactAccount.from(account("bare"));
    CompactAccount full =
        CompactAccount.from(
            account(
                "full",
                "zimbraMailDeliveryAddress: full@example.com",
                "carbonioFeatureTasksEnabled: FALSE",
                "carbonioFeatureChatsEnabled: TRUE",
                "carbonioWscMaxGroupMembers: 64"));
    String[] twinAttributes = {
      "zimbraMailDeliveryAddress: twin@example.com",
      "zimbraMailHost: mbox1.example.com",
      "zimbraCOSId: c0000000-0000-0000-0000-000000000002",
      "zimbraPrefLocale: en-us"
    };
    CompactAccount one = CompactAccount.from(account("twin-one", twinAttributes));
    CompactAccount two = CompactAccount.from(account("twin-two", twinAttributes));

    assertThat(bare.settingNames()).isEmpty();
    assertThat(bare.settingValues()).isEmpty();
    assertThat(bare.addresses()).isEmpty();
    assertThat(bare.tokenIds()).isEmpty();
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
    assertThat(one.domainName()).isSameAs(two.domainName());
    assertThat(one.mailHost()).isSameAs(two.mailHost());
    assertThat(one.cosId()).isSameAs(two.cosId());
    assertThat(one.prefLocale()).isSameAs(two.prefLocale());
    assertThat(one.status()).isSameAs(two.status());
  }
}
