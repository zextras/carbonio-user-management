package com.zextras.carbonio.user_management.ldap;

import com.github.benmanes.caffeine.cache.Ticker;
import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.cache.AddressIndexedCache;
import com.zextras.carbonio.user_management.cache.CacheSettings;
import com.zextras.carbonio.user_management.cache.TtlCache;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@ApplicationScoped
public class CachedDirectory {

  private static final String CONFIG_KEY = LdapDirectory.CONFIG_DN;
  private static final long CONFIG_REFRESH_COOLDOWN_NANOS = TimeUnit.SECONDS.toNanos(10);
  private static final Logger logger = LoggerFactory.getLogger(CachedDirectory.class);

  private final LdapDirectory directory;
  private final TtlCache<String, Optional<Entry>> cosesById;
  private final TtlCache<String, Optional<Entry>> cosesByName;
  private final TtlCache<String, Optional<Entry>> domainsByName;
  private final TtlCache<String, Optional<Entry>> domainsById;
  private final TtlCache<String, Optional<Entry>> servers;
  private final TtlCache<String, Entry> config;
  private final AddressIndexedCache<SessionAccount> accounts;
  private final CacheSettings settings;
  private final Ticker ticker;
  private final long waitBudgetMillis;
  private final Object configLock = new Object();
  private final ExecutorService configRefresher = Executors.newVirtualThreadPerTaskExecutor();
  private final AtomicBoolean configRefreshing = new AtomicBoolean();
  private final AtomicBoolean configRefreshFailing = new AtomicBoolean();
  private volatile boolean configRefreshCooling;
  private volatile long configRefreshNotBefore;
  private ConfigRead configInFlight;
  private Entry configLoaded;
  private long configLoadedStartedAt = Long.MIN_VALUE;

  @Inject
  public CachedDirectory(
      LdapDirectory directory, CacheSettings settings, Ticker ticker, LdapSettings ldapSettings) {
    this.directory = directory;
    this.waitBudgetMillis = ldapSettings.waitBudget().toMillis();
    this.ticker = ticker;
    this.cosesById = new TtlCache<>(settings, ticker, ldapSettings.waitBudget());
    this.cosesByName = new TtlCache<>(settings, ticker, ldapSettings.waitBudget());
    this.domainsByName = new TtlCache<>(settings, ticker, ldapSettings.waitBudget());
    this.domainsById = new TtlCache<>(settings, ticker, ldapSettings.waitBudget());
    this.servers = new TtlCache<>(settings, ticker, ldapSettings.waitBudget());
    this.config = new TtlCache<>(settings, ticker);
    this.accounts =
        new AddressIndexedCache<>(
            settings, ticker, CachedDirectory::addressesOf, ldapSettings.waitBudget());
    this.settings = settings;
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

  public boolean isStaleConfig(Entry entry) {
    synchronized (configLock) {
      return configLoaded != null && configLoaded != entry;
    }
  }

  public void refreshConfigInBackground() {
    if (config.getIfPresent(CONFIG_KEY) != null) {
      return;
    }
    long now = ticker.read();
    if (configRefreshCooling && now - configRefreshNotBefore < 0) {
      return;
    }
    if (!configRefreshing.compareAndSet(false, true)) {
      return;
    }
    try {
      configRefresher.execute(() -> refreshConfig(now));
    } catch (RejectedExecutionException e) {
      configRefreshing.set(false);
    }
  }

  private void refreshConfig(long arrival) {
    try {
      readConfig(arrival, true);
      configRefreshCooling = false;
      configRefreshFailing.set(false);
    } catch (RuntimeException e) {
      configRefreshNotBefore = ticker.read() + CONFIG_REFRESH_COOLDOWN_NANOS;
      configRefreshCooling = true;
      if (!configRefreshFailing.getAndSet(true)) {
        logger.warn(
            "Background reload of the global config failed ({}); cached results keep using the"
                + " last known config and the reload is retried every 10 s while it fails",
            e.getMessage());
      } else {
        logger.debug("Background reload of the global config failed again", e);
      }
    } finally {
      configRefreshing.set(false);
    }
  }

  @PreDestroy
  void shutdown() {
    configRefresher.shutdownNow();
  }

  public Optional<Entry> cachedConfig() {
    return Optional.ofNullable(config.getIfPresent(CONFIG_KEY));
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
        Entry entry = read.result().get(waitBudgetMillis, TimeUnit.MILLISECONDS);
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
    } catch (Throwable e) {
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

  public Optional<SessionAccount> accountById(String id) {
    return Optional.ofNullable(
        accounts.get(
            id,
            key ->
                directory
                    .accountById(key)
                    .map(entry -> newSessionAccount(CompactAccount.from(entry)))
                    .orElse(null)));
  }

  public List<SessionAccount> accountsByIds(Collection<String> ids) {
    List<SessionAccount> found = new ArrayList<>();
    List<String> missing = new ArrayList<>();
    for (String id : ids) {
      accounts.getById(id).ifPresentOrElse(found::add, () -> missing.add(id));
    }
    if (!missing.isEmpty()) {
      for (Entry entry : directory.accountsByIds(missing)) {
        SessionAccount account = newSessionAccount(CompactAccount.from(entry));
        accounts.put(account.account().id(), account);
        found.add(account);
      }
    }
    return found;
  }

  public Optional<SessionAccount> reloadSessionAccount(String id) {
    Optional<SessionAccount> fresh =
        directory
            .accountByIdFromMaster(id)
            .map(entry -> newSessionAccount(CompactAccount.from(entry)));
    if (fresh.isPresent()) {
      accounts.put(id, fresh.get());
    } else {
      accounts.invalidate(id);
    }
    return fresh;
  }

  public record SessionAccount(CompactAccount account, long expiresAtNanos) {}

  private SessionAccount newSessionAccount(CompactAccount account) {
    return new SessionAccount(
        account, ticker.read() + TimeUnit.SECONDS.toNanos(settings.ttlSeconds()));
  }

  private static List<String> addressesOf(SessionAccount session) {
    CompactAccount account = session.account();
    List<String> addresses = new ArrayList<>(account.addresses().length + 1);
    addresses.add(account.name());
    addresses.addAll(Arrays.asList(account.addresses()));
    return addresses;
  }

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

  public Optional<SessionAccount> accountByAddress(String address) {
    Optional<SessionAccount> account = accountByAddressInternal(address);
    if (account.isPresent()) {
      return account;
    }
    return addressInAliasTarget(address).flatMap(this::accountByAddressInternal);
  }

  private Optional<SessionAccount> accountByAddressInternal(String address) {
    Optional<SessionAccount> cached = accounts.getByAddress(address);
    if (cached.isPresent()) {
      return cached;
    }
    return directory
        .accountByAddress(address)
        .map(
            entry -> {
              SessionAccount account = newSessionAccount(CompactAccount.from(entry));
              accounts.put(account.account().id(), account);
              return account;
            });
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
