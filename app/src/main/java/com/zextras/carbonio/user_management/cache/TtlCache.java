// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.Ticker;
import com.zextras.carbonio.user_management.ldap.LdapSettings;
import java.time.Duration;
import java.util.function.Function;

public final class TtlCache<K, V> {

  private final CacheSettings settings;
  private final Cache<K, V> cache;
  private final SingleFlight<K, V> flight;

  public TtlCache(CacheSettings settings, Ticker ticker) {
    this(settings, ticker, LdapSettings.defaults().waitBudget());
  }

  public TtlCache(CacheSettings settings, Ticker ticker, Duration waitBudget) {
    this.settings = settings;
    this.flight = new SingleFlight<>(waitBudget);
    this.cache =
        Caffeine.newBuilder()
            .ticker(ticker)
            .executor(Runnable::run)
            .maximumSize(settings.maxEntries())
            .expireAfter(Expiry.<K, V>writing((k, v) -> Duration.ofSeconds(settings.ttlSeconds())))
            .build();
  }

  public V get(K key, Function<K, V> loader) {
    if (!settings.enabled()) {
      return loader.apply(key);
    }
    V present = cache.getIfPresent(key);
    if (present != null) {
      return present;
    }
    return flight.run(
        key,
        () -> cache.getIfPresent(key),
        loader,
        loaded -> {
          if (!settings.enabled()) {
            return loaded;
          }
          V existing = cache.asMap().putIfAbsent(key, loaded);
          return existing != null ? existing : loaded;
        });
  }

  public V getIfPresent(K key) {
    return cache.getIfPresent(key);
  }

  public void invalidate(K key) {
    flight.forget(key);
    cache.invalidate(key);
  }

  public void put(K key, V value) {
    if (settings.enabled()) {
      flight.forget(key);
      cache.put(key, value);
    }
  }
}
