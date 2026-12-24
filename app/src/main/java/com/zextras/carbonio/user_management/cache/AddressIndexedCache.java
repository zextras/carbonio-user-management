// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.RemovalCause;
import com.github.benmanes.caffeine.cache.Ticker;
import com.zextras.carbonio.user_management.ldap.LdapSettings;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

public final class AddressIndexedCache<V> {

  private static final class Cached<V> {
    private final String id;
    private final V value;
    private final String[] addresses;

    private Cached(String id, V value, String[] addresses) {
      this.id = id;
      this.value = value;
      this.addresses = addresses;
    }
  }

  private final Cache<String, Cached<V>> cache;
  private final ConcurrentHashMap<String, Cached<V>> index = new ConcurrentHashMap<>();
  private final Function<V, Collection<String>> addressesOf;
  private final CacheSettings settings;
  private final SingleFlight<String, Cached<V>> flight;

  public AddressIndexedCache(
      CacheSettings settings, Ticker ticker, Function<V, Collection<String>> addressesOf) {
    this(settings, ticker, addressesOf, LdapSettings.defaults().waitBudget());
  }

  public AddressIndexedCache(
      CacheSettings settings,
      Ticker ticker,
      Function<V, Collection<String>> addressesOf,
      Duration waitBudget) {
    this.settings = settings;
    this.flight = new SingleFlight<>(waitBudget);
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
                  if (value != null) {
                    for (String address : value.addresses) {
                      index.remove(address, value);
                    }
                  }
                })
            .build();
  }

  public Optional<V> getById(String id) {
    return Optional.ofNullable(cache.getIfPresent(id)).map(cached -> cached.value);
  }

  public Optional<V> getByAddress(String address) {
    Cached<V> indexed = index.get(lower(address));
    if (indexed == null || cache.getIfPresent(indexed.id) != indexed) {
      return Optional.empty();
    }
    return Optional.of(indexed.value);
  }

  public V get(String id, Function<String, V> loader) {
    if (!settings.enabled()) {
      return loader.apply(id);
    }
    Cached<V> present = cache.getIfPresent(id);
    if (present == null) {
      present =
          flight.run(
              id,
              () -> cache.getIfPresent(id),
              k -> {
                V loaded = loader.apply(k);
                return loaded == null ? null : describe(k, loaded);
              },
              loaded -> {
                if (!settings.enabled()) {
                  return loaded;
                }
                return cache
                    .asMap()
                    .compute(id, (k, previous) -> previous != null ? previous : register(loaded));
              });
    }
    return present == null ? null : present.value;
  }

  public void put(String id, V value) {
    if (settings.enabled()) {
      flight.forget(id);
      cache
          .asMap()
          .compute(id, (k, previous) -> value == null ? null : register(describe(k, value)));
    }
  }

  public void invalidate(String id) {
    flight.forget(id);
    cache.invalidate(id);
  }

  int indexSize() {
    return index.size();
  }

  private Cached<V> describe(String id, V value) {
    Set<String> lowered = new LinkedHashSet<>();
    addressesOf.apply(value).forEach(address -> lowered.add(lower(address)));
    return new Cached<>(id, value, lowered.toArray(String[]::new));
  }

  private Cached<V> register(Cached<V> cached) {
    for (String address : cached.addresses) {
      index.put(address, cached);
    }
    return cached;
  }

  private static String lower(String address) {
    return address.toLowerCase(Locale.ROOT);
  }
}
