// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.ldap;

import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public record CompactAccount(
    String id,
    String name,
    String domainName,
    String displayName,
    String status,
    String cosId,
    String mailHost,
    String prefLocale,
    String locale,
    boolean externalVirtual,
    boolean globalAdmin,
    String[] settingNames,
    String[] settingValues,
    String[] addresses,
    long[] tokenIds,
    int validityValue) {

  private static final String[] NONE = new String[0];
  private static final long[] NO_TOKENS = new long[0];

  public static CompactAccount from(Entry entry) {
    String name = AccountResolver.accountName(entry);
    int at = name.lastIndexOf('@');
    List<String> names = new ArrayList<>();
    List<String> values = new ArrayList<>();
    for (Attribute attribute : entry.getAttributes()) {
      if (UserMapper.isSetting(attribute.getName())) {
        names.add(UserMapper.canonicalSettingName(attribute.getName()));
        values.add(intern(attribute.getValue()));
      }
    }
    List<String> addresses = new ArrayList<>();
    addAll(addresses, entry.getAttributeValues(ZimbraAttributes.MAIL_ALIAS));
    addAll(addresses, entry.getAttributeValues(ZimbraAttributes.OLD_MAIL_ADDRESS));
    return new CompactAccount(
        entry.getAttributeValue(ZimbraAttributes.ID),
        name,
        at < 0 ? null : name.substring(at + 1).intern(),
        orEmpty(entry.getAttributeValue(ZimbraAttributes.DISPLAY_NAME)),
        UserMapper.status(entry.getAttributeValue(ZimbraAttributes.ACCOUNT_STATUS)),
        intern(entry.getAttributeValue(ZimbraAttributes.COS_ID)),
        intern(entry.getAttributeValue(ZimbraAttributes.MAIL_HOST)),
        intern(entry.getAttributeValue(ZimbraAttributes.PREF_LOCALE)),
        intern(entry.getAttributeValue(ZimbraAttributes.LOCALE)),
        isTrue(entry, ZimbraAttributes.IS_EXTERNAL_VIRTUAL_ACCOUNT),
        isTrue(entry, ZimbraAttributes.IS_ADMIN_ACCOUNT),
        names.isEmpty() ? NONE : names.toArray(String[]::new),
        values.isEmpty() ? NONE : values.toArray(String[]::new),
        addresses.isEmpty() ? NONE : addresses.toArray(String[]::new),
        tokenIds(entry.getAttributeValues(ZimbraAttributes.AUTH_TOKENS)),
        validityValue(entry.getAttributeValue(ZimbraAttributes.AUTH_TOKEN_VALIDITY_VALUE)));
  }

  public boolean isRegistered(long tokenId) {
    return Arrays.binarySearch(tokenIds, tokenId) >= 0;
  }

  private static long[] tokenIds(String[] registered) {
    if (registered == null) {
      return NO_TOKENS;
    }
    long[] ids = new long[registered.length];
    int count = 0;
    for (String value : registered) {
      int bar = value.indexOf('|');
      if (bar > 0) {
        String prefix = value.substring(0, bar);
        try {
          long id = Long.parseLong(prefix);
          if (Long.toString(id).equals(prefix)) {
            ids[count++] = id;
          }
        } catch (NumberFormatException e) {
          continue;
        }
      }
    }
    long[] sorted = Arrays.copyOf(ids, count);
    Arrays.sort(sorted);
    return count == 0 ? NO_TOKENS : sorted;
  }

  private static int validityValue(String value) {
    try {
      return value == null ? -1 : Integer.parseInt(value);
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  private static boolean isTrue(Entry entry, String attribute) {
    return "TRUE".equalsIgnoreCase(entry.getAttributeValue(attribute));
  }

  private static void addAll(List<String> target, String[] values) {
    if (values != null) {
      target.addAll(Arrays.asList(values));
    }
  }

  private static String orEmpty(String value) {
    return value == null ? "" : value;
  }

  private static String intern(String value) {
    return value == null ? null : value.intern();
  }
}
