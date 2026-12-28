// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management;

import com.zextras.carbonio.quarkus.extensions.bootstrap.ConfigKey;

public final class UserManagementServiceConfig {

  private UserManagementServiceConfig() {}

  public static final class NetworkingConfig {
    private NetworkingConfig() {}

    @ConfigKey(
        description =
            "LDAP server URLs, space separated; written at every start from the localconfig key"
                + " ldap_url by /usr/libexec/carbonio-user-management/ldap-config",
        ifNotPresent = "The service does not start")
    public static final String LDAP_URL = "carbonio.ldap.url";

    @ConfigKey(
        description =
            "LDAP master URLs, space separated, used only to reload an account when an auth token"
                + " is not registered on its cached copy (mailbox reloads it from the master);"
                + " written at every start from the localconfig key ldap_master_url by"
                + " /usr/libexec/carbonio-user-management/ldap-config",
        ifNotPresent = "The main LDAP URLs are used")
    public static final String LDAP_MASTER_URL = "carbonio.ldap.master-url";

    @ConfigKey(
        description =
            "Whether to use StartTLS on ldap:// URLs; written at every start from localconfig with"
                + " the same rule mailbox uses",
        ifNotPresent = "No StartTLS on ldap:// URLs")
    public static final String LDAP_STARTTLS = "carbonio.ldap.starttls";
  }

  public static final class ApplicationConfig {
    private ApplicationConfig() {}

    @ConfigKey(
        description =
            "Time to live, in seconds, of every cached value (users, COS, domains, servers,"
                + " global config); a current-user entry never outlives its token; 0 or a negative"
                + " value disables all caches; read once at startup, a change needs a restart; a"
                + " missing or non-numeric value logs a warning and uses the default")
    public static final String CACHE_TTL = "cache.ttl";

    @ConfigKey(
        description =
            "Maximum number of entries of each cache; read once at startup, a change needs a"
                + " restart; a missing, non-numeric or non-positive value logs a warning and uses"
                + " the default")
    public static final String CACHE_MAX_ENTRIES = "cache.max-entries";

    @ConfigKey(
        description = "LDAP bind DN, written by carbonio-user-management-setup",
        ifNotPresent = "The service does not start")
    public static final String LDAP_USERNAME = "ldap-username";

    @ConfigKey(
        description = "LDAP bind password, written by carbonio-user-management-setup",
        ifNotPresent = "The service does not start")
    public static final String LDAP_PASSWORD = "ldap-password";

    @ConfigKey(
        description =
            "LDAP connections per instance, fixed (initial and maximum size, the pool never opens"
                + " more); read once at startup when the pool is built, a change needs a restart;"
                + " a missing, non-numeric or non-positive value logs a warning and uses the"
                + " default")
    public static final String LDAP_POOL_SIZE = "ldap.ldap-pool-size";

    @ConfigKey(
        description =
            "Milliseconds a request waits for a free LDAP connection before it fails with HTTP 424"
                + " without touching LDAP; read once at startup when the pool is built, a change"
                + " needs a restart; a missing, non-numeric or non-positive value logs a warning"
                + " and uses the default")
    public static final String LDAP_POOL_MAX_WAIT = "ldap.ldap-pool-max-wait";

    @ConfigKey(
        description =
            "Milliseconds allowed to open an LDAP connection; read once at startup when the pool"
                + " is built, a change needs a restart; a missing, non-numeric or non-positive"
                + " value logs a warning and uses the default")
    public static final String LDAP_CONNECT_TIMEOUT = "ldap.ldap-connect-timeout";

    @ConfigKey(
        description =
            "Milliseconds to wait for an LDAP response; the operation is then abandoned on the"
                + " server; read once at startup when the pool is built, a change needs a restart;"
                + " a missing, non-numeric or non-positive value logs a warning and uses the"
                + " default")
    public static final String LDAP_RESPONSE_TIMEOUT = "ldap.ldap-response-timeout";

    @ConfigKey(
        description =
            "LDAP connections to the master, fixed, used only when ldap_master_url differs from"
                + " ldap_url, to reload an account whose auth token is not registered on its"
                + " cached copy; read once at startup, a change needs a restart; a missing,"
                + " non-numeric or non-positive value logs a warning and uses the default")
    public static final String LDAP_MASTER_POOL_SIZE = "ldap.ldap-master-pool-size";

    @ConfigKey(
        description =
            "Milliseconds between two background health checks of the idle LDAP connections"
                + " (a read of the root DSE, like mailbox); read once at startup, a change needs a"
                + " restart; a missing, non-numeric or non-positive value logs a warning and uses"
                + " the default")
    public static final String LDAP_HEALTH_CHECK_INTERVAL = "ldap.ldap-health-check-interval";

    @ConfigKey(
        description =
            "Milliseconds the background health check waits for the root DSE before it replaces"
                + " the connection; read once at startup, a change needs a restart; a missing,"
                + " non-numeric or non-positive value logs a warning and uses the default")
    public static final String LDAP_HEALTH_CHECK_MAX_RESPONSE =
        "ldap.ldap-health-check-max-response";

    @ConfigKey(
        description =
            "Maximum Redis connections per instance, used only when zimbraEphemeralBackendURL"
                + " points to Redis; read once at startup, a change needs a restart; a missing,"
                + " non-numeric or non-positive value logs a warning and uses the default")
    public static final String REDIS_POOL_SIZE = "redis.redis-pool-size";

    @ConfigKey(
        description =
            "Milliseconds a request waits for a free Redis connection before it fails with HTTP"
                + " 424; read once at startup, a change needs a restart; a missing, non-numeric or"
                + " non-positive value logs a warning and uses the default")
    public static final String REDIS_POOL_MAX_WAIT = "redis.redis-pool-max-wait";

    @ConfigKey(
        description =
            "Milliseconds allowed to open a Redis connection; read once at startup, a change"
                + " needs a restart; a missing, non-numeric or non-positive value logs a warning"
                + " and uses the default")
    public static final String REDIS_CONNECT_TIMEOUT = "redis.redis-connect-timeout";

    @ConfigKey(
        description =
            "Milliseconds to wait for a Redis response before the request fails with HTTP 424;"
                + " read once at startup, a change needs a restart; a missing, non-numeric or"
                + " non-positive value logs a warning and uses the default")
    public static final String REDIS_RESPONSE_TIMEOUT = "redis.redis-response-timeout";
  }

  public static final long DEFAULT_CACHE_TTL_SECONDS = 900;
  public static final long DEFAULT_CACHE_MAX_ENTRIES = 100_000;
  public static final int DEFAULT_LDAP_POOL_SIZE = 5;
  public static final long DEFAULT_LDAP_POOL_MAX_WAIT_MILLIS = 2_000;
  public static final int DEFAULT_LDAP_CONNECT_TIMEOUT_MILLIS = 3_000;
  public static final long DEFAULT_LDAP_RESPONSE_TIMEOUT_MILLIS = 3_000;
  public static final int DEFAULT_LDAP_MASTER_POOL_SIZE = 1;
  public static final long DEFAULT_LDAP_HEALTH_CHECK_INTERVAL_MILLIS = 30_000;
  public static final long DEFAULT_LDAP_HEALTH_CHECK_MAX_RESPONSE_MILLIS = 30_000;
  public static final long LDAP_WAIT_BUDGET_MARGIN_MILLIS = 2_000;
  public static final int DEFAULT_REDIS_PORT = 6379;
  public static final int DEFAULT_REDIS_POOL_SIZE = 8;
  public static final long DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS = 1_000;
  public static final int DEFAULT_REDIS_CONNECT_TIMEOUT_MILLIS = 1_000;
  public static final int DEFAULT_REDIS_RESPONSE_TIMEOUT_MILLIS = 1_000;

  public static final String AUTH_TOKEN_KEY = "ZM_AUTH_TOKEN";

  public static final class ZimbraAttributes {
    private ZimbraAttributes() {}

    public static final String DISPLAY_NAME = "displayName";
    public static final String ID = "zimbraId";
    public static final String ACCOUNT_STATUS = "zimbraAccountStatus";
    public static final String IS_EXTERNAL_VIRTUAL_ACCOUNT = "zimbraIsExternalVirtualAccount";
    public static final String IS_ADMIN_ACCOUNT = "zimbraIsAdminAccount";
    public static final String MAIL_DELIVERY_ADDRESS = "zimbraMailDeliveryAddress";
    public static final String MAIL_ALIAS = "zimbraMailAlias";
    public static final String OLD_MAIL_ADDRESS = "zimbraOldMailAddress";
    public static final String MAIL_HOST = "zimbraMailHost";
    public static final String COMMON_NAME = "cn";
    public static final String COS_ID = "zimbraCOSId";
    public static final String DOMAIN_NAME = "zimbraDomainName";
    public static final String DOMAIN_TYPE = "zimbraDomainType";
    public static final String DOMAIN_ALIAS_TARGET_ID = "zimbraDomainAliasTargetId";
    public static final String DOMAIN_DEFAULT_COS_ID = "zimbraDomainDefaultCOSId";
    public static final String DOMAIN_DEFAULT_EXTERNAL_COS_ID =
        "zimbraDomainDefaultExternalUserCOSId";
    public static final String DEFAULT_DOMAIN_NAME = "zimbraDefaultDomainName";
    public static final String PUBLIC_SERVICE_HOSTNAME = "zimbraPublicServiceHostname";
    public static final String PUBLIC_SERVICE_PROTOCOL = "zimbraPublicServiceProtocol";
    public static final String PREF_LOCALE = "zimbraPrefLocale";
    public static final String LOCALE = "zimbraLocale";
    public static final String AUTH_TOKEN_KEY = "zimbraAuthTokenKey";
    public static final String AUTH_TOKENS = "zimbraAuthTokens";
    public static final String EPHEMERAL_BACKEND_URL = "zimbraEphemeralBackendURL";
  }

  public static final class ZimbraObjectClasses {
    private ZimbraObjectClasses() {}

    public static final String OBJECT_CLASS = "objectClass";
    public static final String ACCOUNT = "zimbraAccount";
    public static final String DOMAIN = "zimbraDomain";
    public static final String COS = "zimbraCOS";
    public static final String SERVER = "zimbraServer";
    public static final String CALENDAR_RESOURCE = "zimbraCalendarResource";
    public static final String DEFAULT_COS_NAME = "default";
    public static final String DEFAULT_EXTERNAL_COS_NAME = "defaultExternal";
  }

  public static final int MAX_BATCH_USER_IDS = 100;
}
