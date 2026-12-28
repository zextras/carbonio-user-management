// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_CONNECT_TIMEOUT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_POOL_SIZE;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_RESPONSE_TIMEOUT_MILLIS;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import com.zextras.carbonio.user_management.config.NumericSetting;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
public class RedisSettings {

  private final int poolSize;
  private final long poolMaxWaitMillis;
  private final int connectTimeoutMillis;
  private final int responseTimeoutMillis;

  @Inject
  public RedisSettings(ApplicationConfigService configService) {
    this(
        NumericSetting.positiveInt(
            configService, ApplicationConfig.REDIS_POOL_SIZE, DEFAULT_REDIS_POOL_SIZE),
        NumericSetting.positiveLong(
            configService,
            ApplicationConfig.REDIS_POOL_MAX_WAIT,
            DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS),
        NumericSetting.positiveInt(
            configService,
            ApplicationConfig.REDIS_CONNECT_TIMEOUT,
            DEFAULT_REDIS_CONNECT_TIMEOUT_MILLIS),
        NumericSetting.positiveInt(
            configService,
            ApplicationConfig.REDIS_RESPONSE_TIMEOUT,
            DEFAULT_REDIS_RESPONSE_TIMEOUT_MILLIS));
  }

  public RedisSettings(
      int poolSize, long poolMaxWaitMillis, int connectTimeoutMillis, int responseTimeoutMillis) {
    this.poolSize = poolSize;
    this.poolMaxWaitMillis = poolMaxWaitMillis;
    this.connectTimeoutMillis = connectTimeoutMillis;
    this.responseTimeoutMillis = responseTimeoutMillis;
  }

  public static RedisSettings defaults() {
    return new RedisSettings(
        DEFAULT_REDIS_POOL_SIZE,
        DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS,
        DEFAULT_REDIS_CONNECT_TIMEOUT_MILLIS,
        DEFAULT_REDIS_RESPONSE_TIMEOUT_MILLIS);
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

  public int responseTimeoutMillis() {
    return responseTimeoutMillis;
  }
}
