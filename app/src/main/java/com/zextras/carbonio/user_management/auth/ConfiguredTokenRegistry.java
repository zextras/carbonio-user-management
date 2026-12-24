// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.auth.EphemeralBackend.Invalid;
import com.zextras.carbonio.user_management.auth.EphemeralBackend.Ldap;
import com.zextras.carbonio.user_management.auth.EphemeralBackend.Redis;
import com.zextras.carbonio.user_management.auth.RedisTokenRegistry.RetiredException;
import com.zextras.carbonio.user_management.ldap.CachedDirectory;
import com.zextras.carbonio.user_management.ldap.CachedDirectory.SessionAccount;
import com.zextras.carbonio.user_management.ldap.CompactAccount;
import com.zextras.carbonio.user_management.ldap.LdapSettings;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Picks the store from zimbraEphemeralBackendURL of the cached global config, like mailbox.
@ApplicationScoped
public class ConfiguredTokenRegistry implements TokenRegistry {

  private static final Logger logger = LoggerFactory.getLogger(ConfiguredTokenRegistry.class);

  private final CachedDirectory cachedDirectory;
  private final TokenRegistry ldap;
  private final long maxWaitCapMillis;
  private final Function<Redis, RedisTokenRegistry> redisFactory;
  private final Object lock = new Object();
  private volatile Current current;

  @Inject
  public ConfiguredTokenRegistry(CachedDirectory cachedDirectory, LdapSettings ldapSettings) {
    this(cachedDirectory, ldapSettings, RedisTokenRegistry::new);
  }

  ConfiguredTokenRegistry(
      CachedDirectory cachedDirectory,
      LdapSettings ldapSettings,
      Function<Redis, RedisTokenRegistry> redisFactory) {
    this.cachedDirectory = cachedDirectory;
    this.maxWaitCapMillis = ldapSettings.poolMaxWaitMillis();
    this.redisFactory = redisFactory;
    this.ldap = new LdapTokenRegistry(cachedDirectory);
  }

  @Override
  public Optional<SessionAccount> authorize(
      Entry config, SessionAccount account, AuthTokenClaims token) {
    return run(
        () -> forConfig(config).registry(), registry -> registry.authorize(config, account, token));
  }

  @Override
  public boolean revalidatesCachedResults() {
    return lastKnown().revalidatesCachedResults();
  }

  @Override
  public boolean isRegistered(CompactAccount account, AuthTokenClaims token) {
    return run(this::lastKnown, registry -> registry.isRegistered(account, token));
  }

  EphemeralBackend start(Entry config) {
    synchronized (lock) {
      EphemeralBackend backend = EphemeralBackend.from(config, maxWaitCapMillis);
      if (!(backend instanceof Invalid)) {
        install(config, Raw.of(config), backend, current);
      }
      return backend;
    }
  }

  @PreDestroy
  void shutdown() {
    synchronized (lock) {
      if (current != null) {
        close(current.registry());
        current = null;
      }
    }
  }

  private <T> T run(Supplier<TokenRegistry> source, Function<TokenRegistry, T> operation) {
    while (true) {
      try {
        return operation.apply(source.get());
      } catch (RetiredException e) {
        logger.debug("The token store was replaced during the request, retrying on the new one");
      }
    }
  }

  // A cached /myself result must not make an LDAP read: use the config as last seen.
  private TokenRegistry lastKnown() {
    Optional<Entry> cached = cachedDirectory.cachedConfig();
    if (cached.isPresent()) {
      return forConfig(cached.get()).registry();
    }
    Current known = current;
    return known != null ? known.registry() : forConfig(cachedDirectory.config()).registry();
  }

  private Current forConfig(Entry config) {
    Current known = current;
    if (known != null && known.config() == config) {
      return known;
    }
    synchronized (lock) {
      known = current;
      if (known != null && (known.config() == config || cachedDirectory.isStaleConfig(config))) {
        return known;
      }
      Raw raw = Raw.of(config);
      if (known != null && known.raw().equals(raw)) {
        current = new Current(config, raw, known.backend(), known.registry());
        return current;
      }
      return install(config, raw, EphemeralBackend.from(config, maxWaitCapMillis), known);
    }
  }

  private Current install(Entry config, Raw raw, EphemeralBackend backend, Current known) {
    if (known != null && known.backend().equals(backend)) {
      current = new Current(config, raw, backend, known.registry());
      return current;
    }
    Current next = new Current(config, raw, backend, build(backend, known == null));
    current = next;
    if (known != null) {
      close(known.registry());
    }
    return next;
  }

  private TokenRegistry build(EphemeralBackend backend, boolean first) {
    switch (backend) {
      case Ldap l -> {
        if (!first) {
          logger.info("Token registrations are read from LDAP");
        }
        return ldap;
      }
      case Redis r -> {
        logger.info(
            "Token registrations are read from Redis {}:{} (pool size {}, max wait {} ms)",
            r.host(),
            r.port(),
            r.poolSize(),
            r.maxWaitMillis());
        return redisFactory.apply(r);
      }
      case Invalid i -> {
        logger.error("{}: /myself answers 424 for zimbra tokens until it is fixed", i.reason());
        return new UnavailableTokenRegistry(i.reason());
      }
    }
  }

  private static void close(TokenRegistry registry) {
    if (registry instanceof AutoCloseable closeable) {
      try {
        closeable.close();
      } catch (Exception e) {
        logger.warn("Closing the previous token store failed", e);
      }
    }
  }

  private record Raw(String url, String poolSize, String poolTimeout) {
    static Raw of(Entry config) {
      return new Raw(
          config.getAttributeValue(ZimbraAttributes.EPHEMERAL_BACKEND_URL),
          config.getAttributeValue(ZimbraAttributes.SSDB_RESOURCE_POOL_SIZE),
          config.getAttributeValue(ZimbraAttributes.SSDB_RESOURCE_POOL_TIMEOUT));
    }
  }

  private record Current(Entry config, Raw raw, EphemeralBackend backend, TokenRegistry registry) {}

  private static final class UnavailableTokenRegistry implements TokenRegistry {

    private final String reason;

    UnavailableTokenRegistry(String reason) {
      this.reason = reason;
    }

    @Override
    public Optional<SessionAccount> authorize(
        Entry config, SessionAccount account, AuthTokenClaims token) {
      throw unavailable();
    }

    @Override
    public boolean revalidatesCachedResults() {
      return true;
    }

    @Override
    public boolean isRegistered(CompactAccount account, AuthTokenClaims token) {
      throw unavailable();
    }

    private TokenStoreUnavailableException unavailable() {
      return new TokenStoreUnavailableException(reason, null);
    }
  }
}
