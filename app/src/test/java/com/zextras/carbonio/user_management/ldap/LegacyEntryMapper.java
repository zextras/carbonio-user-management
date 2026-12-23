// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.ldap;

import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraObjectClasses;
import com.zextras.carbonio.user_management.record.UserInfo;
import com.zextras.carbonio.user_management.record.UserMyself;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/** The mapping of a full LDAP {@link Entry} as it was before accounts were cached compactly. */
final class LegacyEntryMapper {

  private static final Set<String> ACCOUNT_STATUSES =
      Set.of("active", "maintenance", "locked", "closed", "lockout", "pending");
  private static final Map<String, String> SETTING_NAMES = settingNames();

  private final CachedDirectory directory;
  private final Entry account;
  private final String name;
  private final Optional<Entry> domain;
  private final Optional<Entry> cos;

  LegacyEntryMapper(Entry account, CachedDirectory directory) {
    this.directory = directory;
    this.account = account;
    this.name = AccountResolver.accountName(account);
    int at = name.lastIndexOf('@');
    this.domain = at < 0 ? Optional.empty() : directory.domainByName(name.substring(at + 1));
    this.cos = cos(external());
  }

  private static Map<String, String> settingNames() {
    Map<String, String> canonical = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    UserMapper.SETTING_ATTRIBUTES.forEach(setting -> canonical.put(setting, setting));
    return canonical;
  }

  private boolean external() {
    return isTrue(account, ZimbraAttributes.IS_EXTERNAL_VIRTUAL_ACCOUNT);
  }

  private Optional<Entry> cos(boolean external) {
    Optional<Entry> cos =
        Optional.ofNullable(account.getAttributeValue(ZimbraAttributes.COS_ID))
            .flatMap(directory::cosById);
    if (cos.isPresent()) {
      return cos;
    }
    cos =
        domain
            .map(
                d ->
                    d.getAttributeValue(
                        external
                            ? ZimbraAttributes.DOMAIN_DEFAULT_EXTERNAL_COS_ID
                            : ZimbraAttributes.DOMAIN_DEFAULT_COS_ID))
            .flatMap(directory::cosById);
    if (cos.isPresent()) {
      return cos;
    }
    return directory.cosByName(
        external
            ? ZimbraObjectClasses.DEFAULT_EXTERNAL_COS_NAME
            : ZimbraObjectClasses.DEFAULT_COS_NAME);
  }

  UserInfo userInfo() {
    return new UserInfo(
        account.getAttributeValue(ZimbraAttributes.ID),
        name,
        Optional.ofNullable(account.getAttributeValue(ZimbraAttributes.DISPLAY_NAME)).orElse(""),
        Optional.ofNullable(publicServiceUrl()).orElse(""),
        status(),
        external() ? "GUEST" : "INTERNAL",
        cosId(),
        domain.map(d -> d.getAttributeValue(ZimbraAttributes.ID)).orElse(null),
        isTrue(account, ZimbraAttributes.IS_ADMIN_ACCOUNT));
  }

  UserMyself myself() {
    UserInfo info = userInfo();
    Map<String, String> inherited = new TreeMap<>();
    cos.ifPresent(c -> putSingleValued(c, inherited));
    putSingleValued(account, inherited);
    List<String> features =
        inherited.entrySet().stream()
            .filter(e -> e.getKey().startsWith(UserMapper.FEATURE_PREFIX))
            .filter(e -> Boolean.parseBoolean(e.getValue()))
            .map(Map.Entry::getKey)
            .toList();
    Map<String, String> capabilities = new TreeMap<>();
    inherited.forEach(
        (key, value) -> {
          if (UserMapper.CAPABILITY_PREFIXES.stream().anyMatch(key::startsWith)) {
            capabilities.put(key, value);
          }
        });
    return new UserMyself(
        info.userId(),
        info.email(),
        info.fullName(),
        info.domain(),
        info.status(),
        info.type(),
        info.cosId(),
        info.domainId(),
        info.isGlobalAdmin(),
        locale(),
        features,
        capabilities);
  }

  List<String> aliasesAndOldAddresses() {
    return Stream.concat(
            values(ZimbraAttributes.MAIL_ALIAS), values(ZimbraAttributes.OLD_MAIL_ADDRESS))
        .toList();
  }

  List<String> indexedAddresses() {
    List<String> addresses = new ArrayList<>();
    addresses.add(name);
    addresses.addAll(aliasesAndOldAddresses());
    return addresses;
  }

  boolean isRegistered(String tokenId) {
    String[] registered = account.getAttributeValues(ZimbraAttributes.AUTH_TOKENS);
    if (registered == null) {
      return false;
    }
    for (String value : registered) {
      int bar = value.indexOf('|');
      if (bar > 0 && value.substring(0, bar).equals(tokenId)) {
        return true;
      }
    }
    return false;
  }

  int validityValue() {
    String value = account.getAttributeValue(ZimbraAttributes.AUTH_TOKEN_VALIDITY_VALUE);
    try {
      return value == null ? -1 : Integer.parseInt(value);
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  private Stream<String> values(String attribute) {
    String[] values = account.getAttributeValues(attribute);
    return values == null ? Stream.empty() : Stream.of(values);
  }

  private String cosId() {
    String explicit = account.getAttributeValue(ZimbraAttributes.COS_ID);
    if (explicit != null) {
      return explicit;
    }
    return cos.map(c -> c.getAttributeValue(ZimbraAttributes.ID)).orElse(null);
  }

  private String status() {
    String status = account.getAttributeValue(ZimbraAttributes.ACCOUNT_STATUS);
    if (status == null || !ACCOUNT_STATUSES.contains(status)) {
      return "ACTIVE";
    }
    return status.toUpperCase(Locale.ROOT);
  }

  private String accountOrCos(String attribute) {
    String own = account.getAttributeValue(attribute);
    if (own != null) {
      return own;
    }
    return cos.map(c -> c.getAttributeValue(attribute)).orElse(null);
  }

  private String publicServiceUrl() {
    if (domain.isPresent()) {
      String hostname = domainInherited(ZimbraAttributes.PUBLIC_SERVICE_HOSTNAME);
      if (hostname != null && !hostname.isBlank()) {
        String protocol =
            Optional.ofNullable(domainInherited(ZimbraAttributes.PUBLIC_SERVICE_PROTOCOL))
                .orElse("http");
        return protocol + "://" + hostname;
      }
    }
    int at = name.lastIndexOf('@');
    return at < 0 ? null : name.substring(at + 1);
  }

  private String domainInherited(String attribute) {
    String own = domain.orElseThrow().getAttributeValue(attribute);
    return own != null ? own : directory.config().getAttributeValue(attribute);
  }

  private String locale() {
    String[] candidates = {
      accountOrCos(ZimbraAttributes.PREF_LOCALE),
      accountOrCos(ZimbraAttributes.LOCALE),
      domain.map(d -> d.getAttributeValue(ZimbraAttributes.LOCALE)).orElse(null),
      Optional.ofNullable(account.getAttributeValue(ZimbraAttributes.MAIL_HOST))
          .flatMap(directory::serverByName)
          .map(s -> s.getAttributeValue(ZimbraAttributes.LOCALE))
          .orElse(null),
      directory.config().getAttributeValue(ZimbraAttributes.LOCALE)
    };
    for (String value : candidates) {
      if (value != null) {
        return UserMapper.toLocale(value).toString();
      }
    }
    return Locale.ENGLISH.toString();
  }

  private static void putSingleValued(Entry entry, Map<String, String> values) {
    for (Attribute attribute : entry.getAttributes()) {
      String attributeName = attribute.getName();
      if (attributeName.startsWith(UserMapper.FEATURE_PREFIX)
          || UserMapper.CAPABILITY_PREFIXES.stream().anyMatch(attributeName::startsWith)) {
        values.put(SETTING_NAMES.getOrDefault(attributeName, attributeName), attribute.getValue());
      }
    }
  }

  private static boolean isTrue(Entry entry, String attribute) {
    return "TRUE".equalsIgnoreCase(entry.getAttributeValue(attribute));
  }
}
