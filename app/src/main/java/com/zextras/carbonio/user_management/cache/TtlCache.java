// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;
import java.util.function.Function;

public final class TtlCache<K, V> {

  private final CacheSettings settings;
  private final Cache<K, V> cache;

  public TtlCache(CacheSettings settings, Ticker ticker) {
    this.settings = settings;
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
    return cache.get(key, loader);
  }

  public V getIfPresent(K key) {
    return cache.getIfPresent(key);
  }

  public void invalidate(K key) {
    cache.invalidate(key);
  }

  public void put(K key, V value) {
    if (settings.enabled()) {
      cache.put(key, value);
    }
  }
}
