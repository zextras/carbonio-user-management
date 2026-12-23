package com.zextras.carbonio.user_management.ldap;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.LDAP_WAIT_BUDGET_MILLIS;

import com.github.benmanes.caffeine.cache.Ticker;
import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.cache.CacheSettings;
import com.zextras.carbonio.user_management.cache.TtlCache;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
  private final Ticker ticker;
  private final Object configLock = new Object();
  private ConfigRead configInFlight;
  private Entry configLoaded;
  private long configLoadedStartedAt = Long.MIN_VALUE;

  @Inject
  public CachedDirectory(LdapDirectory directory, CacheSettings settings, Ticker ticker) {
    this.directory = directory;
    this.ticker = ticker;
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

  public long now() {
    return ticker.read();
  }

  public Entry config() {
    return readConfig(Long.MIN_VALUE, false);
  }

  public Entry reloadConfig(long arrivalNanos) {
    return readConfig(arrivalNanos, true);
  }

  private Entry readConfig(long arrivalNanos, boolean reuseLoaded) {
    while (true) {
      ConfigRead read;
      boolean leader = false;
      boolean joinable;
      synchronized (configLock) {
        if (!reuseLoaded) {
          Entry cached = config.getIfPresent(CONFIG_KEY);
          if (cached != null) {
            return cached;
          }
        } else if (configLoaded != null && configLoadedStartedAt >= arrivalNanos) {
          return configLoaded;
        }
        read = configInFlight;
        if (read == null) {
          read = new ConfigRead(ticker.read());
          configInFlight = read;
          leader = true;
        }
        joinable = read.startedAt() >= arrivalNanos;
      }
      if (leader) {
        return load(read);
      }
      try {
        Entry entry = read.result().get(LDAP_WAIT_BUDGET_MILLIS, TimeUnit.MILLISECONDS);
        if (joinable) {
          return entry;
        }
      } catch (ExecutionException e) {
        if (joinable) {
          throw e.getCause() instanceof RuntimeException re
              ? re
              : new DirectoryException("Global config read failed", e.getCause());
        }
      } catch (TimeoutException e) {
        throw new DirectoryException("Timed out waiting for the global config read", e);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new DirectoryException("Interrupted waiting for the global config read", e);
      }
    }
  }

  private Entry load(ConfigRead read) {
    try {
      Entry fresh = directory.config();
      synchronized (configLock) {
        config.put(CONFIG_KEY, fresh);
        configLoaded = fresh;
        configLoadedStartedAt = read.startedAt();
        configInFlight = null;
      }
      read.result().complete(fresh);
      return fresh;
    } catch (RuntimeException e) {
      synchronized (configLock) {
        configInFlight = null;
      }
      read.result().completeExceptionally(e);
      throw e;
    }
  }

  private record ConfigRead(long startedAt, CompletableFuture<Entry> result) {
    ConfigRead(long startedAt) {
      this(startedAt, new CompletableFuture<>());
    }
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

  public Optional<SessionAccount> reloadSessionAccount(
      String id, Integer reloadedForValidityValue) {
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
        .flatMap(alias -> directory.accountByAddress(alias, LdapDirectory.ACCOUNT_INFO_ATTRIBUTES));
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
