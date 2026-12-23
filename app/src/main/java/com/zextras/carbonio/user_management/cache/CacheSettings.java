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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
public class CacheSettings {

  private static final long CONFIG_CACHE_SECONDS = 60;
  private static final String TTL_MEMO_KEY = "ttl";
  static final long DEFAULT_TTL_SECONDS = 900;

  private static final Logger logger = LoggerFactory.getLogger(CacheSettings.class);

  private final ApplicationConfigService configService;
  private final long maxEntries;
  private final Cache<String, Long> ttlMemo;
  private volatile String lastRejectedTtl;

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
    return ttlMemo.get(TTL_MEMO_KEY, k -> readTtl());
  }

  public long maxEntries() {
    return maxEntries;
  }

  private long readTtl() {
    String raw = configService.get(ApplicationConfig.CACHE_TTL).orElse(null);
    if (raw == null) {
      return DEFAULT_TTL_SECONDS;
    }
    Long parsed = parsePositive(raw);
    if (parsed != null) {
      lastRejectedTtl = null;
      return parsed;
    }
    if (!raw.equals(lastRejectedTtl)) {
      lastRejectedTtl = raw;
      logger.warn(
          "Ignoring {}={}: it must be a positive number of seconds, using {}",
          ApplicationConfig.CACHE_TTL,
          raw,
          DEFAULT_TTL_SECONDS);
    }
    return DEFAULT_TTL_SECONDS;
  }

  private static Long parsePositive(String raw) {
    try {
      long value = Long.parseLong(raw.trim());
      return value > 0 ? value : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private long read(String key) {
    return configService
        .get(key)
        .map(Long::parseLong)
        .orElseThrow(() -> new IllegalStateException("Missing config value " + key));
  }
}
