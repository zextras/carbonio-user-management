// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class CacheSettingsTest {

  private static ApplicationConfigService config(Map<String, String> values) {
    ApplicationConfigService service = mock(ApplicationConfigService.class);
    values.forEach((k, v) -> when(service.get(k)).thenReturn(Optional.of(v)));
    return service;
  }

  @Test
  void readsBothValues() {
    CacheSettings settings =
        new CacheSettings(
            config(
                Map.of(
                    ApplicationConfig.CACHE_TTL,
                    "120",
                    ApplicationConfig.CACHE_MAX_ENTRIES,
                    "50")));

    assertThat(settings.ttlSeconds()).isEqualTo(120);
    assertThat(settings.maxEntries()).isEqualTo(50);
    assertThat(settings.enabled()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-3"})
  void zeroOrNegativeTtlDisables(String ttl) {
    assertThat(new CacheSettings(config(Map.of(ApplicationConfig.CACHE_TTL, ttl))).enabled())
        .isFalse();
  }

  static Stream<Map<String, String>> absentOrInvalidValues() {
    return Stream.of(
        Map.of(),
        Map.of(ApplicationConfig.CACHE_TTL, "soon", ApplicationConfig.CACHE_MAX_ENTRIES, "0"),
        Map.of(
            ApplicationConfig.CACHE_TTL,
            "99999999999999999999",
            ApplicationConfig.CACHE_MAX_ENTRIES,
            "-1"));
  }

  @ParameterizedTest
  @MethodSource("absentOrInvalidValues")
  void absentOrInvalidValuesFallBackToTheDefaults(Map<String, String> values) {
    CacheSettings settings = new CacheSettings(config(values));

    assertThat(settings.ttlSeconds()).isEqualTo(900);
    assertThat(settings.maxEntries()).isEqualTo(100_000);
  }

  @Test
  void theTtlIsReadOnceAtStartup() {
    ApplicationConfigService service = config(Map.of(ApplicationConfig.CACHE_TTL, "60"));
    CacheSettings settings = new CacheSettings(service);
    when(service.get(ApplicationConfig.CACHE_TTL)).thenReturn(Optional.of("0"));

    assertThat(settings.ttlSeconds()).isEqualTo(60);
    assertThat(settings.enabled()).isTrue();
    verify(service, times(1)).get(ApplicationConfig.CACHE_TTL);
  }
}
