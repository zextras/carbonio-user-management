// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.JedisPoolConfig;

class RedisSettingsTest {

  private static ApplicationConfigService config(Map<String, String> values) {
    ApplicationConfigService service = mock(ApplicationConfigService.class);
    values.forEach((k, v) -> when(service.get(k)).thenReturn(Optional.of(v)));
    return service;
  }

  @Test
  void configuredValuesReachThePoolAndTheClient() {
    RedisSettings settings =
        new RedisSettings(
            config(
                Map.of(
                    ApplicationConfig.REDIS_POOL_SIZE, "3",
                    ApplicationConfig.REDIS_POOL_MAX_WAIT, "250",
                    ApplicationConfig.REDIS_CONNECT_TIMEOUT, "1500",
                    ApplicationConfig.REDIS_RESPONSE_TIMEOUT, "700")));

    JedisPoolConfig pool = RedisTokenRegistry.poolConfig(settings);
    DefaultJedisClientConfig client = RedisTokenRegistry.clientConfig(settings);

    assertThat(pool.getMaxTotal()).isEqualTo(3);
    assertThat(pool.getMaxIdle()).isEqualTo(3);
    assertThat(pool.getMaxWaitDuration().toMillis()).isEqualTo(250);
    assertThat(client.getConnectionTimeoutMillis()).isEqualTo(1_500);
    assertThat(client.getSocketTimeoutMillis()).isEqualTo(700);
  }

  static Stream<Map<String, String>> absentInvalidOrOutOfRangeValues() {
    return Stream.of(
        Map.of(),
        Map.of(
            ApplicationConfig.REDIS_POOL_SIZE, "0",
            ApplicationConfig.REDIS_POOL_MAX_WAIT, "-5",
            ApplicationConfig.REDIS_CONNECT_TIMEOUT, "fast",
            ApplicationConfig.REDIS_RESPONSE_TIMEOUT, "3000000000"));
  }

  @ParameterizedTest
  @MethodSource("absentInvalidOrOutOfRangeValues")
  void absentInvalidOrOutOfRangeValuesFallBackToTheDefaults(Map<String, String> values) {
    RedisSettings settings = new RedisSettings(config(values));

    assertThat(settings.poolSize()).isEqualTo(8);
    assertThat(settings.poolMaxWaitMillis()).isEqualTo(1_000);
    assertThat(settings.connectTimeoutMillis()).isEqualTo(1_000);
    assertThat(settings.responseTimeoutMillis()).isEqualTo(1_000);
  }
}
