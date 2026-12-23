// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import com.zextras.carbonio.user_management.logging.LogCapture;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LdapSettingsTest {

  private static ApplicationConfigService config(Map<String, String> values) {
    ApplicationConfigService service = mock(ApplicationConfigService.class);
    values.forEach((k, v) -> when(service.get(k)).thenReturn(Optional.of(v)));
    return service;
  }

  @Test
  void theKeysMatchTheConsulKvNames() {
    assertThat(ApplicationConfig.LDAP_POOL_SIZE).isEqualTo("ldap.ldap-pool-size");
    assertThat(ApplicationConfig.LDAP_POOL_MAX_WAIT).isEqualTo("ldap.ldap-pool-max-wait");
    assertThat(ApplicationConfig.LDAP_CONNECT_TIMEOUT).isEqualTo("ldap.ldap-connect-timeout");
    assertThat(ApplicationConfig.LDAP_RESPONSE_TIMEOUT).isEqualTo("ldap.ldap-response-timeout");
  }

  @Test
  void absentKeysGiveTheDefaultsAndWarnOncePerKey() {
    try (LogCapture logs = new LogCapture()) {
      LdapSettings settings = new LdapSettings(config(Map.of()));

      assertThat(settings.poolSize()).isEqualTo(5);
      assertThat(settings.poolMaxWaitMillis()).isEqualTo(2_000);
      assertThat(settings.connectTimeoutMillis()).isEqualTo(3_000);
      assertThat(settings.responseTimeoutMillis()).isEqualTo(3_000);
      assertThat(logs.lines().stream().filter(l -> l.startsWith("WARN")).toList())
          .hasSize(4)
          .anyMatch(l -> l.contains("ldap.ldap-pool-size") && l.contains("default 5"))
          .anyMatch(l -> l.contains("ldap.ldap-pool-max-wait") && l.contains("default 2000"))
          .anyMatch(l -> l.contains("ldap.ldap-connect-timeout") && l.contains("default 3000"))
          .anyMatch(l -> l.contains("ldap.ldap-response-timeout") && l.contains("default 3000"));
    }
  }

  @Test
  void configuredValuesAreUsedWithoutWarnings() {
    try (LogCapture logs = new LogCapture()) {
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
      assertThat(logs.lines()).noneMatch(l -> l.startsWith("WARN"));
    }
  }

  @Test
  void invalidValuesFallBackToTheDefaultsWithAWarningNamingTheKey() {
    try (LogCapture logs = new LogCapture()) {
      LdapSettings settings =
          new LdapSettings(
              config(
                  Map.of(
                      ApplicationConfig.LDAP_POOL_SIZE, "0",
                      ApplicationConfig.LDAP_POOL_MAX_WAIT, "-5",
                      ApplicationConfig.LDAP_CONNECT_TIMEOUT, "fast",
                      ApplicationConfig.LDAP_RESPONSE_TIMEOUT, "99999999999999999999")));

      assertThat(settings.poolSize()).isEqualTo(5);
      assertThat(settings.poolMaxWaitMillis()).isEqualTo(2_000);
      assertThat(settings.connectTimeoutMillis()).isEqualTo(3_000);
      assertThat(settings.responseTimeoutMillis()).isEqualTo(3_000);
      assertThat(logs.lines().stream().filter(l -> l.startsWith("WARN")).toList())
          .hasSize(4)
          .anyMatch(l -> l.contains("ldap.ldap-pool-size") && l.contains("(value: 0)"))
          .anyMatch(l -> l.contains("ldap.ldap-pool-max-wait") && l.contains("(value: -5)"))
          .anyMatch(l -> l.contains("ldap.ldap-connect-timeout") && l.contains("(value: fast)"))
          .anyMatch(l -> l.contains("ldap.ldap-response-timeout"));
    }
  }

  @Test
  void aSizeOrConnectTimeoutBeyondAnIntFallsBack() {
    LdapSettings settings =
        new LdapSettings(
            config(
                Map.of(
                    ApplicationConfig.LDAP_POOL_SIZE, "3000000000",
                    ApplicationConfig.LDAP_CONNECT_TIMEOUT, "3000000000")));

    assertThat(settings.poolSize()).isEqualTo(5);
    assertThat(settings.connectTimeoutMillis()).isEqualTo(3_000);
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
