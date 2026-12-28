// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.zextras.carbonio.user_management.UserManagementServiceConfig;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class ConfigDefaultsTest {

  private static final String PREFIX = "application-config.";

  @Test
  void theFallbacksInTheCodeAreTheDefaultsOfApplicationProperties() throws IOException {
    Properties properties = new Properties();
    try (InputStream in = getClass().getResourceAsStream("/application.properties")) {
      properties.load(in);
    }
    Map<String, Long> fallbacks =
        Map.ofEntries(
            Map.entry(
                ApplicationConfig.CACHE_TTL, UserManagementServiceConfig.DEFAULT_CACHE_TTL_SECONDS),
            Map.entry(
                ApplicationConfig.CACHE_MAX_ENTRIES,
                UserManagementServiceConfig.DEFAULT_CACHE_MAX_ENTRIES),
            Map.entry(
                ApplicationConfig.LDAP_POOL_SIZE,
                (long) UserManagementServiceConfig.DEFAULT_LDAP_POOL_SIZE),
            Map.entry(
                ApplicationConfig.LDAP_POOL_MAX_WAIT,
                UserManagementServiceConfig.DEFAULT_LDAP_POOL_MAX_WAIT_MILLIS),
            Map.entry(
                ApplicationConfig.LDAP_CONNECT_TIMEOUT,
                (long) UserManagementServiceConfig.DEFAULT_LDAP_CONNECT_TIMEOUT_MILLIS),
            Map.entry(
                ApplicationConfig.LDAP_RESPONSE_TIMEOUT,
                UserManagementServiceConfig.DEFAULT_LDAP_RESPONSE_TIMEOUT_MILLIS),
            Map.entry(
                ApplicationConfig.LDAP_MASTER_POOL_SIZE,
                (long) UserManagementServiceConfig.DEFAULT_LDAP_MASTER_POOL_SIZE),
            Map.entry(
                ApplicationConfig.LDAP_HEALTH_CHECK_INTERVAL,
                UserManagementServiceConfig.DEFAULT_LDAP_HEALTH_CHECK_INTERVAL_MILLIS),
            Map.entry(
                ApplicationConfig.LDAP_HEALTH_CHECK_MAX_RESPONSE,
                UserManagementServiceConfig.DEFAULT_LDAP_HEALTH_CHECK_MAX_RESPONSE_MILLIS),
            Map.entry(
                ApplicationConfig.REDIS_POOL_SIZE,
                (long) UserManagementServiceConfig.DEFAULT_REDIS_POOL_SIZE),
            Map.entry(
                ApplicationConfig.REDIS_POOL_MAX_WAIT,
                UserManagementServiceConfig.DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS),
            Map.entry(
                ApplicationConfig.REDIS_CONNECT_TIMEOUT,
                (long) UserManagementServiceConfig.DEFAULT_REDIS_CONNECT_TIMEOUT_MILLIS),
            Map.entry(
                ApplicationConfig.REDIS_RESPONSE_TIMEOUT,
                (long) UserManagementServiceConfig.DEFAULT_REDIS_RESPONSE_TIMEOUT_MILLIS));

    assertThat(
            properties.stringPropertyNames().stream()
                .filter(name -> name.startsWith(PREFIX))
                .map(name -> name.substring(PREFIX.length())))
        .containsExactlyInAnyOrderElementsOf(fallbacks.keySet());
    fallbacks.forEach(
        (key, fallback) ->
            assertThat(properties.getProperty(PREFIX + key))
                .as(key)
                .isEqualTo(Long.toString(fallback)));
  }
}
