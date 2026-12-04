// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ConfigKey;

public final class UserManagementServiceConfig {

  private UserManagementServiceConfig() {}

  public static final class NetworkingConfig {
    private NetworkingConfig() {}

    @ConfigKey(description = "Host of the carbonio-mailbox-internal-api upstream (sidecar)")
    public static final String MAILBOX_INTERNAL_HOST = "carbonio.mailbox.internal.host";

    @ConfigKey(description = "Port of the carbonio-mailbox-internal-api upstream (sidecar)")
    public static final String MAILBOX_INTERNAL_PORT = "carbonio.mailbox.internal.port";
  }

  public static final class ApplicationConfig {
    private ApplicationConfig() {}

    @ConfigKey(
        description =
            "Max time to live of the cached current-user information, in seconds, capped by the"
                + " remaining validity of the token; 0 or a negative value disables the cache",
        ifNotPresent = "Remaining validity of the token")
    public static final String CACHE_USERMYSELF_TTL = "cache.usermyself-ttl";

    @ConfigKey(
        description =
            "Time to live of the cached user information, in seconds; 0 disables the cache")
    public static final String CACHE_USERINFO_TTL = "cache.userinfo-ttl";
  }

  public static final String AUTH_TOKEN_KEY = "ZM_AUTH_TOKEN";

  public static final class ZimbraAttributes {
    private ZimbraAttributes() {}

    public static final String DISPLAY_NAME = "displayName";
    public static final String ID = "zimbraId";
    public static final String ACCOUNT_STATUS = "zimbraAccountStatus";
    public static final String IS_EXTERNAL_VIRTUAL_ACCOUNT = "zimbraIsExternalVirtualAccount";
  }

  public static final class ZimbraPreferences {
    private ZimbraPreferences() {}

    public static final String LOCALE = "zimbraPrefLocale";
  }

  public static final int MAX_BATCH_USER_IDS = 100;
}
