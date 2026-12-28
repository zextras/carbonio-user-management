// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.config;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PositiveSetting {

  private static final Logger logger = LoggerFactory.getLogger(PositiveSetting.class);

  private PositiveSetting() {}

  public static int intValue(ApplicationConfigService configService, String key, int fallback) {
    return (int) read(configService, key, fallback, Integer.MAX_VALUE);
  }

  public static long longValue(ApplicationConfigService configService, String key, long fallback) {
    return read(configService, key, fallback, Long.MAX_VALUE / 4);
  }

  private static long read(
      ApplicationConfigService configService, String key, long fallback, long limit) {
    String raw = configService.get(key).orElse(null);
    long value = parse(raw);
    if (value > 0 && value <= limit) {
      return value;
    }
    logger.warn(
        "Config {} is missing or not a positive number (value: {}), using the default {}",
        key,
        raw,
        fallback);
    return fallback;
  }

  private static long parse(String raw) {
    try {
      return raw == null ? -1 : Long.parseLong(raw.trim());
    } catch (NumberFormatException e) {
      return -1;
    }
  }
}
