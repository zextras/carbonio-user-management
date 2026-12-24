// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;

import com.unboundid.ldap.sdk.Entry;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UserMapperLocaleTest {

  private Locale original;

  @BeforeEach
  void saveDefault() {
    original = Locale.getDefault();
  }

  @AfterEach
  void restoreDefault() {
    Locale.setDefault(original);
  }

  private static ResolvedAccount account(String... accountLines) {
    String[] lines = new String[3 + accountLines.length];
    lines[0] = "dn: uid=user,ou=people,dc=example,dc=com";
    lines[1] = "zimbraId: a0000000-0000-0000-0000-000000000001";
    lines[2] = "zimbraMailDeliveryAddress: user@example.com";
    System.arraycopy(accountLines, 0, lines, 3, accountLines.length);
    return new ResolvedAccount(
        CompactAccount.from(entry(lines)),
        Optional.empty(),
        Optional.empty(),
        () -> entry("dn: cn=config,cn=zimbra"));
  }

  private static Entry entry(String... lines) {
    try {
      return new Entry(lines);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void withoutAnyLocaleItFallsBackToTheJvmDefault() {
    Locale.setDefault(Locale.ITALY);

    assertThat(UserMapper.locale(account(), name -> Optional.empty())).isEqualTo("it_IT");
  }

  @Test
  void aConfiguredLocaleWinsOverTheJvmDefault() {
    Locale.setDefault(Locale.ITALY);

    assertThat(UserMapper.locale(account("zimbraPrefLocale: de"), name -> Optional.empty()))
        .isEqualTo("de");
  }
}
