// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.ldap;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_CONNECT_TIMEOUT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_HEALTH_CHECK_INTERVAL_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_HEALTH_CHECK_MAX_RESPONSE_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_MASTER_POOL_SIZE;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_POOL_MAX_WAIT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_POOL_SIZE;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_RESPONSE_TIMEOUT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.LDAP_WAIT_BUDGET_MARGIN_MILLIS;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import com.zextras.carbonio.user_management.config.NumericSetting;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.time.Duration;

@Singleton
public class LdapSettings {

  private final int poolSize;
  private final long poolMaxWaitMillis;
  private final int connectTimeoutMillis;
  private final long responseTimeoutMillis;
  private final int masterPoolSize;
  private final long healthCheckIntervalMillis;
  private final long healthCheckMaxResponseMillis;

  @Inject
  public LdapSettings(ApplicationConfigService configService) {
    this(
        NumericSetting.positiveInt(
            configService, ApplicationConfig.LDAP_POOL_SIZE, DEFAULT_LDAP_POOL_SIZE),
        NumericSetting.positiveLong(
            configService, ApplicationConfig.LDAP_POOL_MAX_WAIT, DEFAULT_LDAP_POOL_MAX_WAIT_MILLIS),
        NumericSetting.positiveInt(
            configService,
            ApplicationConfig.LDAP_CONNECT_TIMEOUT,
            DEFAULT_LDAP_CONNECT_TIMEOUT_MILLIS),
        NumericSetting.positiveLong(
            configService,
            ApplicationConfig.LDAP_RESPONSE_TIMEOUT,
            DEFAULT_LDAP_RESPONSE_TIMEOUT_MILLIS),
        NumericSetting.positiveInt(
            configService, ApplicationConfig.LDAP_MASTER_POOL_SIZE, DEFAULT_LDAP_MASTER_POOL_SIZE),
        NumericSetting.positiveLong(
            configService,
            ApplicationConfig.LDAP_HEALTH_CHECK_INTERVAL,
            DEFAULT_LDAP_HEALTH_CHECK_INTERVAL_MILLIS),
        NumericSetting.positiveLong(
            configService,
            ApplicationConfig.LDAP_HEALTH_CHECK_MAX_RESPONSE,
            DEFAULT_LDAP_HEALTH_CHECK_MAX_RESPONSE_MILLIS));
  }

  public LdapSettings(
      int poolSize, long poolMaxWaitMillis, int connectTimeoutMillis, long responseTimeoutMillis) {
    this(
        poolSize,
        poolMaxWaitMillis,
        connectTimeoutMillis,
        responseTimeoutMillis,
        DEFAULT_LDAP_MASTER_POOL_SIZE,
        DEFAULT_LDAP_HEALTH_CHECK_INTERVAL_MILLIS,
        DEFAULT_LDAP_HEALTH_CHECK_MAX_RESPONSE_MILLIS);
  }

  public LdapSettings(
      int poolSize,
      long poolMaxWaitMillis,
      int connectTimeoutMillis,
      long responseTimeoutMillis,
      int masterPoolSize,
      long healthCheckIntervalMillis,
      long healthCheckMaxResponseMillis) {
    this.poolSize = poolSize;
    this.poolMaxWaitMillis = poolMaxWaitMillis;
    this.connectTimeoutMillis = connectTimeoutMillis;
    this.responseTimeoutMillis = responseTimeoutMillis;
    this.masterPoolSize = masterPoolSize;
    this.healthCheckIntervalMillis = healthCheckIntervalMillis;
    this.healthCheckMaxResponseMillis = healthCheckMaxResponseMillis;
  }

  public static LdapSettings defaults() {
    return new LdapSettings(
        DEFAULT_LDAP_POOL_SIZE,
        DEFAULT_LDAP_POOL_MAX_WAIT_MILLIS,
        DEFAULT_LDAP_CONNECT_TIMEOUT_MILLIS,
        DEFAULT_LDAP_RESPONSE_TIMEOUT_MILLIS);
  }

  public int poolSize() {
    return poolSize;
  }

  public long poolMaxWaitMillis() {
    return poolMaxWaitMillis;
  }

  public int connectTimeoutMillis() {
    return connectTimeoutMillis;
  }

  public long responseTimeoutMillis() {
    return responseTimeoutMillis;
  }

  public int masterPoolSize() {
    return masterPoolSize;
  }

  public long healthCheckIntervalMillis() {
    return healthCheckIntervalMillis;
  }

  public long healthCheckMaxResponseMillis() {
    return healthCheckMaxResponseMillis;
  }

  public Duration waitBudget() {
    return Duration.ofMillis(
        poolMaxWaitMillis + responseTimeoutMillis + LDAP_WAIT_BUDGET_MARGIN_MILLIS);
  }
}
