// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.benmanes.caffeine.cache.Ticker;
import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import java.util.Optional;

public final class TestCacheSettings {

  private TestCacheSettings() {}

  public static CacheSettings of(long ttlSeconds, long maxEntries, Ticker ticker) {
    ApplicationConfigService configService = mock(ApplicationConfigService.class);
    when(configService.get("cache.ttl")).thenReturn(Optional.of(Long.toString(ttlSeconds)));
    when(configService.get("cache.max-entries")).thenReturn(Optional.of(Long.toString(maxEntries)));
    return new CacheSettings(configService, ticker);
  }

  public static CacheSettings of(long ttlSeconds, Ticker ticker) {
    return of(ttlSeconds, 100_000, ticker);
  }
}
