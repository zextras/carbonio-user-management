package com.zextras.carbonio.user_management.ldap;

import com.github.benmanes.caffeine.cache.Ticker;
import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.cache.CacheSettings;
import com.zextras.carbonio.user_management.cache.TtlCache;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Locale;
import java.util.Optional;

@ApplicationScoped
public class CachedDirectory {

  private static final String CONFIG_KEY = LdapDirectory.CONFIG_DN;

  private final LdapDirectory directory;
  private final TtlCache<String, Optional<Entry>> cosesById;
  private final TtlCache<String, Optional<Entry>> cosesByName;
  private final TtlCache<String, Optional<Entry>> domainsByName;
  private final TtlCache<String, Optional<Entry>> domainsById;
  private final TtlCache<String, Optional<Entry>> servers;
  private final TtlCache<String, Entry> config;
  private final TtlCache<String, SessionAccount> sessionAccounts;

  @Inject
  public CachedDirectory(LdapDirectory directory, CacheSettings settings, Ticker ticker) {
    this.directory = directory;
    this.cosesById = new TtlCache<>(settings, ticker);
    this.cosesByName = new TtlCache<>(settings, ticker);
    this.domainsByName = new TtlCache<>(settings, ticker);
    this.domainsById = new TtlCache<>(settings, ticker);
    this.servers = new TtlCache<>(settings, ticker);
    this.config = new TtlCache<>(settings, ticker);
    this.sessionAccounts = new TtlCache<>(settings, ticker);
  }

  public Optional<Entry> cosById(String id) {
    return cosesById.get(id, directory::cosById);
  }

  public Optional<Entry> cosByName(String name) {
    return cosesByName.get(name, directory::cosByName);
  }

  public Optional<Entry> domainByName(String name) {
    String key = LdapDirectory.toAsciiDomain(name).toLowerCase(Locale.ROOT);
    return domainsByName.get(key, directory::domainByName);
  }

  public Optional<Entry> domainById(String id) {
    return domainsById.get(id, directory::domainById);
  }

  public Optional<Entry> serverByName(String name) {
    return servers.get(name, directory::serverByName);
  }

  public Entry config() {
    return config.get(CONFIG_KEY, k -> directory.config());
  }

  public Entry reloadConfig() {
    Entry fresh = directory.config();
    config.put(CONFIG_KEY, fresh);
    return fresh;
  }

  public Optional<SessionAccount> sessionAccount(String id) {
    return Optional.ofNullable(
        sessionAccounts.get(
            id,
            key ->
                directory
                    .accountById(key, LdapDirectory.ACCOUNT_SESSION_ATTRIBUTES)
                    .map(entry -> new SessionAccount(entry, null))
                    .orElse(null)));
  }

  public Optional<SessionAccount> reloadSessionAccount(String id, Integer reloadedForValidityValue) {
    Optional<SessionAccount> fresh =
        directory
            .accountById(id, LdapDirectory.ACCOUNT_SESSION_ATTRIBUTES)
            .map(entry -> new SessionAccount(entry, reloadedForValidityValue));
    if (fresh.isPresent()) {
      sessionAccounts.put(id, fresh.get());
    } else {
      sessionAccounts.invalidate(id);
    }
    return fresh;
  }

  public record SessionAccount(Entry entry, Integer highestValidityReloadedFor) {}

  public String fixupAddress(String email) {
    String address = email.trim();
    int at = address.indexOf('@');
    if (at < 0) {
      String defaultDomain = config().getAttributeValue(ZimbraAttributes.DEFAULT_DOMAIN_NAME);
      if (defaultDomain == null) {
        throw new IllegalArgumentException("No domain in address and no default domain");
      }
      return address + "@" + defaultDomain;
    }
    return address.substring(0, at + 1) + LdapDirectory.toAsciiDomain(address.substring(at + 1));
  }

  public Optional<Entry> accountByAddress(String address) {
    Optional<Entry> account =
        directory.accountByAddress(address, LdapDirectory.ACCOUNT_INFO_ATTRIBUTES);
    if (account.isPresent()) {
      return account;
    }
    return addressInAliasTarget(address)
        .flatMap(
            alias -> directory.accountByAddress(alias, LdapDirectory.ACCOUNT_INFO_ATTRIBUTES));
  }

  private Optional<String> addressInAliasTarget(String address) {
    int at = address.indexOf('@');
    if (at < 0 || address.indexOf('@', at + 1) >= 0) {
      return Optional.empty();
    }
    return domainByName(address.substring(at + 1))
        .filter(domain -> !"local".equalsIgnoreCase(domainType(domain)))
        .map(domain -> domain.getAttributeValue(ZimbraAttributes.DOMAIN_ALIAS_TARGET_ID))
        .flatMap(this::domainById)
        .map(target -> target.getAttributeValue(ZimbraAttributes.DOMAIN_NAME))
        .map(targetName -> address.substring(0, at) + "@" + targetName);
  }

  private static String domainType(Entry domain) {
    String type = domain.getAttributeValue(ZimbraAttributes.DOMAIN_TYPE);
    return type == null ? "local" : type;
  }
}
