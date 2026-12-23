// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.RemovalCause;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

public final class AddressIndexedCache<V> {

  private record Cached<V>(V value, Set<String> addresses, AtomicBoolean indexed) {}

  private final Cache<String, Cached<V>> cache;
  private final ConcurrentHashMap<String, String> addressToId = new ConcurrentHashMap<>();
  private final Function<V, Collection<String>> addressesOf;

  public AddressIndexedCache(
      CacheSettings settings, Ticker ticker, Function<V, Collection<String>> addressesOf) {
    this.addressesOf = addressesOf;
    this.cache =
        Caffeine.newBuilder()
            .ticker(ticker)
            .executor(Runnable::run)
            .maximumSize(settings.maxEntries())
            .expireAfter(
                Expiry.<String, Cached<V>>writing(
                    (k, v) -> Duration.ofSeconds(settings.ttlSeconds())))
            .removalListener(
                (String key, Cached<V> value, RemovalCause cause) -> {
                  if (key != null && value != null) {
                    for (String address : value.addresses()) {
                      if (!holdsAddress(key, address)) {
                        addressToId.remove(address, key);
                      }
                    }
                  }
                })
            .build();
  }

  public Optional<V> getById(String id) {
    return Optional.ofNullable(cache.getIfPresent(id)).map(Cached::value);
  }

  public Optional<V> getByAddress(String address) {
    String key = lower(address);
    String id = addressToId.get(key);
    if (id == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(cache.getIfPresent(id))
        .filter(cached -> cached.addresses().contains(key))
        .map(Cached::value);
  }

  public V get(String id, Function<String, V> loader) {
    Cached<V> cached = cache.get(id, k -> wrap(loader.apply(k)));
    if (cached == null) {
      return null;
    }
    index(id, cached);
    return cached.value();
  }

  public void put(String id, V value) {
    Cached<V> cached = wrap(value);
    cache.put(id, cached);
    index(id, cached);
  }

  public void invalidate(String id) {
    cache.invalidate(id);
  }

  private Cached<V> wrap(V value) {
    if (value == null) {
      return null;
    }
    Set<String> addresses = new HashSet<>();
    addressesOf.apply(value).forEach(address -> addresses.add(lower(address)));
    return new Cached<>(value, Set.copyOf(addresses), new AtomicBoolean());
  }

  private void index(String id, Cached<V> cached) {
    if (cached.indexed().compareAndSet(false, true)) {
      cached.addresses().forEach(address -> addressToId.put(address, id));
    }
  }

  private boolean holdsAddress(String id, String address) {
    Cached<V> current = cache.policy().getIfPresentQuietly(id);
    return current != null && current.addresses().contains(address);
  }

  private static String lower(String address) {
    return address.toLowerCase(Locale.ROOT);
  }
}
