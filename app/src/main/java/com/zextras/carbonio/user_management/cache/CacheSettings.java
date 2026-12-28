// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_CACHE_MAX_ENTRIES;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_CACHE_TTL_SECONDS;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import com.zextras.carbonio.user_management.config.NumericSetting;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
public class CacheSettings {

  private final long ttlSeconds;
  private final long maxEntries;

  @Inject
  public CacheSettings(ApplicationConfigService configService) {
    this(
        NumericSetting.anyLong(
            configService, ApplicationConfig.CACHE_TTL, DEFAULT_CACHE_TTL_SECONDS),
        NumericSetting.positiveLong(
            configService, ApplicationConfig.CACHE_MAX_ENTRIES, DEFAULT_CACHE_MAX_ENTRIES));
  }

  public CacheSettings(long ttlSeconds, long maxEntries) {
    this.ttlSeconds = ttlSeconds;
    this.maxEntries = maxEntries;
  }

  public long ttlSeconds() {
    return ttlSeconds;
  }

  public boolean enabled() {
    return ttlSeconds > 0;
  }

  public long maxEntries() {
    return maxEntries;
  }
}
