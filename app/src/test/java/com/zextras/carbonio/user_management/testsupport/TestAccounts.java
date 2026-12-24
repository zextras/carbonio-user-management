// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.testsupport;

import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.ldap.CompactAccount;

public final class TestAccounts {

  private TestAccounts() {}

  public static CompactAccount account(String id, boolean calendarResource) {
    Entry entry =
        new Entry(
            "uid=user,dc=root",
            new Attribute("zimbraId", id),
            new Attribute("zimbraMailDeliveryAddress", "user@example.com"));
    entry.addAttribute("objectClass", "zimbraAccount");
    if (calendarResource) {
      entry.addAttribute("objectClass", "zimbraCalendarResource");
    }
    return CompactAccount.from(entry);
  }
}
