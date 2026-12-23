// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.concurrent.TimeUnit;

@Singleton
public class CacheSettings {

  private static final long CONFIG_CACHE_SECONDS = 60;
  private static final String TTL_MEMO_KEY = "ttl";

  private final ApplicationConfigService configService;
  private final long maxEntries;
  private final Cache<String, Long> ttlMemo;

  @Inject
  public CacheSettings(ApplicationConfigService configService, Ticker ticker) {
    this.configService = configService;
    this.maxEntries = read(ApplicationConfig.CACHE_MAX_ENTRIES);
    this.ttlMemo =
        Caffeine.newBuilder()
            .ticker(ticker)
            .expireAfterWrite(CONFIG_CACHE_SECONDS, TimeUnit.SECONDS)
            .build();
  }

  public long ttlSeconds() {
    return ttlMemo.get(TTL_MEMO_KEY, k -> read(ApplicationConfig.CACHE_TTL));
  }

  public boolean enabled() {
    return ttlSeconds() > 0;
  }

  public long maxEntries() {
    return maxEntries;
  }

  private long read(String key) {
    return configService
        .get(key)
        .map(Long::parseLong)
        .orElseThrow(() -> new IllegalStateException("Missing config value " + key));
  }
}
