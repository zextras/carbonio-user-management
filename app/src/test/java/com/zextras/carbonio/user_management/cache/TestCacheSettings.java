// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

public final class TestCacheSettings {

  private TestCacheSettings() {}

  public static CacheSettings of(long ttlSeconds, long maxEntries) {
    return new CacheSettings(ttlSeconds, maxEntries);
  }

  public static CacheSettings of(long ttlSeconds) {
    return of(ttlSeconds, 100_000);
  }
}
