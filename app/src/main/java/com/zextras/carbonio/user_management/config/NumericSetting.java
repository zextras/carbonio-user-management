// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.config;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import java.util.OptionalLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class NumericSetting {

  private static final Logger logger = LoggerFactory.getLogger(NumericSetting.class);

  private NumericSetting() {}

  public static int positiveInt(ApplicationConfigService configService, String key, int fallback) {
    return (int) read(configService, key, fallback, 1, Integer.MAX_VALUE, "a positive number");
  }

  public static long positiveLong(
      ApplicationConfigService configService, String key, long fallback) {
    return read(configService, key, fallback, 1, Long.MAX_VALUE / 4, "a positive number");
  }

  public static long anyLong(ApplicationConfigService configService, String key, long fallback) {
    return read(configService, key, fallback, Long.MIN_VALUE, Long.MAX_VALUE, "a number");
  }

  private static long read(
      ApplicationConfigService configService,
      String key,
      long fallback,
      long min,
      long max,
      String expected) {
    String raw = configService.get(key).orElse(null);
    OptionalLong value = parse(raw);
    if (value.isPresent() && value.getAsLong() >= min && value.getAsLong() <= max) {
      return value.getAsLong();
    }
    logger.warn(
        "Config {} is missing or not {} (value: {}), using the default {}",
        key,
        expected,
        raw,
        fallback);
    return fallback;
  }

  private static OptionalLong parse(String raw) {
    try {
      return raw == null ? OptionalLong.empty() : OptionalLong.of(Long.parseLong(raw.trim()));
    } catch (NumberFormatException e) {
      return OptionalLong.empty();
    }
  }
}
