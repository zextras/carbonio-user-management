// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.RemovalCause;
import com.github.benmanes.caffeine.cache.Ticker;
import com.zextras.carbonio.user_management.record.UserInfo;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cache for {@link UserInfo}, keyed by userId with a secondary index by address.
 *
 * <p>Each entry's TTL is read from {@code cache.ttl} at insertion time via Caffeine's {@code
 * VarExpiration} API, so config changes on Consul take effect immediately without restart. The
 * cache holds at most {@code cache.max-entries} entries.
 *
 * <p>The index ({@code addressToUserId}) maps the lowercased primary email, every {@code
 * zimbraMailAlias} and every {@code zimbraOldMailAddress} of the entry to its userId. Caffeine's
 * {@code removalListener} drops the index keys of an expired, evicted, replaced or invalidated
 * entry, but only those that still point to that userId and that the cache does not hold in a newer
 * value of the same user.
 */
@Singleton
public class UserInfoCache {

  private record Cached(UserInfo info, Set<String> addresses) {}

  private final Cache<String, Cached> cache;
  private final ConcurrentHashMap<String, String> addressToUserId;
  private final CacheSettings settings;

  @Inject
  public UserInfoCache(CacheSettings settings, Ticker ticker) {
    this.settings = settings;
    this.addressToUserId = new ConcurrentHashMap<>();
    this.cache =
        Caffeine.newBuilder()
            .ticker(ticker)
            .executor(Runnable::run)
            .maximumSize(settings.maxEntries())
            .expireAfter(
                Expiry.<String, Cached>creating((k, v) -> Duration.ofNanos(Long.MAX_VALUE)))
            .removalListener(
                (String key, Cached value, RemovalCause cause) -> {
                  if (key != null && value != null) {
                    for (String address : value.addresses()) {
                      if (!holdsAddress(key, address)) {
                        addressToUserId.remove(address, key);
                      }
                    }
                  }
                })
            .build();
  }

  private boolean holdsAddress(String userId, String address) {
    Cached current = cache.policy().getIfPresentQuietly(userId);
    return current != null && current.addresses().contains(address);
  }

  public Optional<UserInfo> getByUserId(String userId) {
    return Optional.ofNullable(cache.getIfPresent(userId)).map(Cached::info);
  }

  public Optional<UserInfo> getByEmail(String email) {
    String address = lower(email);
    String userId = addressToUserId.get(address);
    if (userId == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(cache.getIfPresent(userId))
        .filter(cached -> cached.addresses().contains(address))
        .map(Cached::info);
  }

  public void put(UserInfo userInfo) {
    put(userInfo, Set.of());
  }

  public void put(UserInfo userInfo, Collection<String> aliases) {
    put(userInfo, aliases, Duration.ofSeconds(settings.ttlSeconds()));
  }

  public void put(UserInfo userInfo, Collection<String> aliases, Duration ttl) {
    if (ttl.isZero() || ttl.isNegative()) {
      return;
    }
    Set<String> addresses = new HashSet<>();
    if (userInfo.email() != null) {
      addresses.add(lower(userInfo.email()));
    }
    aliases.forEach(alias -> addresses.add(lower(alias)));
    cache
        .policy()
        .expireVariably()
        .orElseThrow()
        .put(
            userInfo.userId(),
            new Cached(userInfo, Set.copyOf(addresses)),
            ttl);
    addresses.forEach(address -> addressToUserId.put(address, userInfo.userId()));
  }

  public void invalidate(String userId) {
    cache.invalidate(userId);
  }

  public boolean isCacheEnabled() {
    return settings.enabled();
  }

  void clearAll() {
    cache.invalidateAll();
    addressToUserId.clear();
  }

  private static String lower(String address) {
    return address.toLowerCase(Locale.ROOT);
  }
}
