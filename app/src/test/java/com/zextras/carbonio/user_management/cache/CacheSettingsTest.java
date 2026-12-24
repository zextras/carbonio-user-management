// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.quarkus.extensions.bootstrap.ConfigKey;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import com.zextras.carbonio.user_management.testsupport.FakeTime;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class CacheSettingsTest {

  private final ApplicationConfigService configService = mock(ApplicationConfigService.class);
  private final FakeTime time = new FakeTime();

  private CacheSettings settings() {
    return new CacheSettings(configService, time.ticker());
  }

  @Test
  void theKeysAreTheTwoSharedOnes() {
    assertThat(ApplicationConfig.CACHE_TTL).isEqualTo("cache.ttl");
    assertThat(ApplicationConfig.CACHE_MAX_ENTRIES).isEqualTo("cache.max-entries");
  }

  @Test
  void bothKeysAreDeclaredWithADescription() throws Exception {
    for (String name : new String[] {"CACHE_TTL", "CACHE_MAX_ENTRIES"}) {
      Field field = ApplicationConfig.class.getField(name);
      assertThat(field.getAnnotation(ConfigKey.class).description()).isNotBlank();
    }
  }

  @Test
  void noOtherCacheKeyIsDeclared() {
    assertThat(Arrays.stream(ApplicationConfig.class.getFields()).map(Field::getName))
        .filteredOn(name -> name.startsWith("CACHE_"))
        .containsExactlyInAnyOrder("CACHE_TTL", "CACHE_MAX_ENTRIES");
  }

  @Test
  void defaultsAreInApplicationProperties() throws IOException {
    Properties properties = new Properties();
    try (InputStream in = getClass().getResourceAsStream("/application.properties")) {
      properties.load(in);
    }

    assertThat(properties.getProperty("application-config.cache.ttl")).isEqualTo("900");
    assertThat(properties.getProperty("application-config.cache.max-entries")).isEqualTo("100000");
    assertThat(properties.stringPropertyNames())
        .noneMatch(name -> name.contains("userinfo-ttl") || name.contains("usermyself-ttl"));
  }

  @Test
  void readsBothValues() {
    when(configService.get("cache.ttl")).thenReturn(Optional.of("120"));
    when(configService.get("cache.max-entries")).thenReturn(Optional.of("50"));

    CacheSettings settings = settings();

    assertThat(settings.ttlSeconds()).isEqualTo(120);
    assertThat(settings.maxEntries()).isEqualTo(50);
    assertThat(settings.enabled()).isTrue();
  }

  @Test
  void zeroOrNegativeTtlDisables() {
    when(configService.get("cache.max-entries")).thenReturn(Optional.of("50"));
    when(configService.get("cache.ttl")).thenReturn(Optional.of("0"));
    assertThat(settings().enabled()).isFalse();

    when(configService.get("cache.ttl")).thenReturn(Optional.of("-3"));
    assertThat(settings().enabled()).isFalse();
  }

  @Test
  void ttlIsMemoizedFor60sAndRefreshedAfter() {
    when(configService.get("cache.max-entries")).thenReturn(Optional.of("50"));
    when(configService.get("cache.ttl")).thenReturn(Optional.of("60"));
    CacheSettings settings = settings();

    settings.ttlSeconds();
    time.setNanos(TimeUnit.SECONDS.toNanos(30));
    settings.ttlSeconds();
    verify(configService, times(1)).get("cache.ttl");

    time.setNanos(TimeUnit.SECONDS.toNanos(61));
    when(configService.get("cache.ttl")).thenReturn(Optional.of("0"));
    assertThat(settings.enabled()).isFalse();
    verify(configService, times(2)).get("cache.ttl");
  }

  @Test
  void maxEntriesIsReadOnlyAtStartup() {
    when(configService.get("cache.ttl")).thenReturn(Optional.of("60"));
    when(configService.get("cache.max-entries")).thenReturn(Optional.of("50"));
    CacheSettings settings = settings();

    when(configService.get("cache.max-entries")).thenReturn(Optional.of("7"));
    time.setNanos(TimeUnit.HOURS.toNanos(1));

    assertThat(settings.maxEntries()).isEqualTo(50);
  }

  @Test
  void aMissingValueFailsLoudly() {
    when(configService.get("cache.max-entries")).thenReturn(Optional.empty());

    assertThatThrownBy(this::settings).isInstanceOf(IllegalStateException.class);
  }
}
