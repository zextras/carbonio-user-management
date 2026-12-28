// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class LdapSettingsTest {

  private static ApplicationConfigService config(Map<String, String> values) {
    ApplicationConfigService service = mock(ApplicationConfigService.class);
    values.forEach((k, v) -> when(service.get(k)).thenReturn(Optional.of(v)));
    return service;
  }

  @Test
  void configuredValuesAreUsed() {
    LdapSettings settings =
        new LdapSettings(
            config(
                Map.of(
                    ApplicationConfig.LDAP_POOL_SIZE, "9",
                    ApplicationConfig.LDAP_POOL_MAX_WAIT, "500",
                    ApplicationConfig.LDAP_CONNECT_TIMEOUT, "1500",
                    ApplicationConfig.LDAP_RESPONSE_TIMEOUT, "7000")));

    assertThat(settings.poolSize()).isEqualTo(9);
    assertThat(settings.poolMaxWaitMillis()).isEqualTo(500);
    assertThat(settings.connectTimeoutMillis()).isEqualTo(1_500);
    assertThat(settings.responseTimeoutMillis()).isEqualTo(7_000);
  }

  @Test
  void theMasterPoolAndTheHealthCheckAreConfigurable() {
    LdapSettings settings =
        new LdapSettings(
            config(
                Map.of(
                    ApplicationConfig.LDAP_MASTER_POOL_SIZE, "3",
                    ApplicationConfig.LDAP_HEALTH_CHECK_INTERVAL, "10000",
                    ApplicationConfig.LDAP_HEALTH_CHECK_MAX_RESPONSE, "4000")));

    assertThat(settings.masterPoolSize()).isEqualTo(3);
    assertThat(settings.healthCheckIntervalMillis()).isEqualTo(10_000);
    assertThat(settings.healthCheckMaxResponseMillis()).isEqualTo(4_000);
  }

  static Stream<Map<String, String>> absentInvalidOrOutOfRangeValues() {
    return Stream.of(
        Map.of(),
        Map.of(
            ApplicationConfig.LDAP_POOL_SIZE, "0",
            ApplicationConfig.LDAP_POOL_MAX_WAIT, "-5",
            ApplicationConfig.LDAP_CONNECT_TIMEOUT, "fast",
            ApplicationConfig.LDAP_RESPONSE_TIMEOUT, "99999999999999999999",
            ApplicationConfig.LDAP_MASTER_POOL_SIZE, "0",
            ApplicationConfig.LDAP_HEALTH_CHECK_INTERVAL, "often",
            ApplicationConfig.LDAP_HEALTH_CHECK_MAX_RESPONSE, "-1"),
        Map.of(
            ApplicationConfig.LDAP_POOL_SIZE, "3000000000",
            ApplicationConfig.LDAP_CONNECT_TIMEOUT, "3000000000"));
  }

  @ParameterizedTest
  @MethodSource("absentInvalidOrOutOfRangeValues")
  void absentInvalidOrOutOfRangeValuesFallBackToTheDefaults(Map<String, String> values) {
    LdapSettings settings = new LdapSettings(config(values));

    assertThat(settings.poolSize()).isEqualTo(5);
    assertThat(settings.poolMaxWaitMillis()).isEqualTo(2_000);
    assertThat(settings.connectTimeoutMillis()).isEqualTo(3_000);
    assertThat(settings.responseTimeoutMillis()).isEqualTo(3_000);
    assertThat(settings.masterPoolSize()).isEqualTo(1);
    assertThat(settings.healthCheckIntervalMillis()).isEqualTo(30_000);
    assertThat(settings.healthCheckMaxResponseMillis()).isEqualTo(30_000);
  }

  @Test
  void theWaiterBudgetIsMaxWaitPlusResponseTimeoutPlusTwoSeconds() {
    assertThat(LdapSettings.defaults().waitBudget()).isEqualTo(Duration.ofMillis(7_000));
    assertThat(new LdapSettings(5, 1_000, 3_000, 4_000).waitBudget())
        .isEqualTo(Duration.ofMillis(7_000));
    assertThat(
            new LdapSettings(
                    config(
                        Map.of(
                            ApplicationConfig.LDAP_POOL_MAX_WAIT, "250",
                            ApplicationConfig.LDAP_RESPONSE_TIMEOUT, "10000")))
                .waitBudget())
        .isEqualTo(Duration.ofMillis(12_250));
  }
}
