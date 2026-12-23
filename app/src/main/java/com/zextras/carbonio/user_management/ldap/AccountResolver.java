package com.zextras.carbonio.user_management.ldap;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraObjectClasses;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.naming.ldap.Rdn;

@ApplicationScoped
public class AccountResolver {

  private final CachedDirectory directory;

  @Inject
  public AccountResolver(CachedDirectory directory) {
    this.directory = directory;
  }

  public ResolvedAccount resolve(Entry account) {
    return new Lookups().resolve(account);
  }

  public List<ResolvedAccount> resolveAll(List<Entry> accounts) {
    Lookups lookups = new Lookups();
    return accounts.stream().map(lookups::resolve).toList();
  }

  private final class Lookups {

    private final Map<String, Optional<Entry>> domains = new HashMap<>();
    private final Map<String, Optional<Entry>> cosesById = new HashMap<>();
    private final Map<String, Optional<Entry>> cosesByName = new HashMap<>();
    private Entry config;

    private ResolvedAccount resolve(Entry account) {
      String name = accountName(account);
      int at = name.lastIndexOf('@');
      Optional<Entry> domain =
          at < 0
              ? Optional.empty()
              : domains.computeIfAbsent(name.substring(at + 1), directory::domainByName);
      boolean external =
          ResolvedAccount.isTrue(account, ZimbraAttributes.IS_EXTERNAL_VIRTUAL_ACCOUNT);
      return new ResolvedAccount(
          account, name, domain, cos(account, domain, external), this::config);
    }

    private Optional<Entry> cos(Entry account, Optional<Entry> domain, boolean external) {
      Optional<Entry> cos =
          Optional.ofNullable(account.getAttributeValue(ZimbraAttributes.COS_ID))
              .flatMap(this::cosById);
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
              .flatMap(this::cosById);
      if (cos.isPresent()) {
        return cos;
      }
      return cosesByName.computeIfAbsent(
          external
              ? ZimbraObjectClasses.DEFAULT_EXTERNAL_COS_NAME
              : ZimbraObjectClasses.DEFAULT_COS_NAME,
          directory::cosByName);
    }

    private Optional<Entry> cosById(String id) {
      return cosesById.computeIfAbsent(id, directory::cosById);
    }

    private Entry config() {
      if (config == null) {
        config = directory.config();
      }
      return config;
    }
  }

  public static String accountName(Entry account) {
    String deliveryAddress = account.getAttributeValue(ZimbraAttributes.MAIL_DELIVERY_ADDRESS);
    if (deliveryAddress != null) {
      return deliveryAddress;
    }
    return dnToEmail(account.getDN());
  }

  static String dnToEmail(String dn) {
    String[] parts = dn.split(",");
    StringBuilder domain = new StringBuilder(dn.length());
    String localPart = null;
    for (int i = 0; i < parts.length; i++) {
      if (parts[i].startsWith("dc=")) {
        if (domain.length() > 0) {
          domain.append('.');
        }
        domain.append(unescapeRdnValue(dn, parts[i].substring(3)));
      } else if (i == 0 && parts[i].startsWith("uid=")) {
        localPart = unescapeRdnValue(dn, parts[i].substring(4));
      } else if (i == 0 && parts[i].startsWith("cn=")) {
        localPart = unescapeRdnValue(dn, parts[i].substring(3));
      }
    }
    if (localPart == null) {
      throw new DirectoryException("Unable to map dn [" + dn + "] to email", null);
    }
    return domain.length() == 0 ? localPart : localPart + "@" + domain;
  }

  private static String unescapeRdnValue(String dn, String value) {
    try {
      if (Rdn.unescapeValue(value) instanceof String unescaped) {
        return unescaped;
      }
    } catch (IllegalArgumentException e) {
      throw new DirectoryException("Unable to map dn [" + dn + "] to email", e);
    }
    throw new DirectoryException("Unable to map dn [" + dn + "] to email", null);
  }
}
