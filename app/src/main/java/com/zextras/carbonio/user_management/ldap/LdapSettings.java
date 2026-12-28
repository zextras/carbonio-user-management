// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.ldap;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_CONNECT_TIMEOUT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_POOL_MAX_WAIT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_POOL_SIZE;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_RESPONSE_TIMEOUT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.LDAP_WAIT_BUDGET_MARGIN_MILLIS;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import com.zextras.carbonio.user_management.config.PositiveSetting;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.time.Duration;

@Singleton
public class LdapSettings {

  private final int poolSize;
  private final long poolMaxWaitMillis;
  private final int connectTimeoutMillis;
  private final long responseTimeoutMillis;

  @Inject
  public LdapSettings(ApplicationConfigService configService) {
    this(
        PositiveSetting.intValue(
            configService, ApplicationConfig.LDAP_POOL_SIZE, DEFAULT_LDAP_POOL_SIZE),
        PositiveSetting.longValue(
            configService, ApplicationConfig.LDAP_POOL_MAX_WAIT, DEFAULT_LDAP_POOL_MAX_WAIT_MILLIS),
        PositiveSetting.intValue(
            configService,
            ApplicationConfig.LDAP_CONNECT_TIMEOUT,
            DEFAULT_LDAP_CONNECT_TIMEOUT_MILLIS),
        PositiveSetting.longValue(
            configService,
            ApplicationConfig.LDAP_RESPONSE_TIMEOUT,
            DEFAULT_LDAP_RESPONSE_TIMEOUT_MILLIS));
  }

  public LdapSettings(
      int poolSize, long poolMaxWaitMillis, int connectTimeoutMillis, long responseTimeoutMillis) {
    this.poolSize = poolSize;
    this.poolMaxWaitMillis = poolMaxWaitMillis;
    this.connectTimeoutMillis = connectTimeoutMillis;
    this.responseTimeoutMillis = responseTimeoutMillis;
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

  public Duration waitBudget() {
    return Duration.ofMillis(
        poolMaxWaitMillis + responseTimeoutMillis + LDAP_WAIT_BUDGET_MARGIN_MILLIS);
  }
}
