package com.zextras.carbonio.user_management.ldap;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.LDAP_CONNECT_TIMEOUT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.LDAP_MASTER_MAX_POOL_SIZE;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.LDAP_MASTER_POOL_SIZE;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.LDAP_MAX_POOL_SIZE;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.LDAP_POOL_HEALTH_CHECK_INTERVAL_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.LDAP_POOL_MAX_WAIT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.LDAP_POOL_SIZE;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.LDAP_RESPONSE_TIMEOUT_MILLIS;

import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.PostConnectProcessor;
import com.unboundid.ldap.sdk.SimpleBindRequest;
import com.unboundid.ldap.sdk.StartTLSPostConnectProcessor;
import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.quarkus.extensions.bootstrap.NetworkingConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.NetworkingConfig;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Disposes;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@ApplicationScoped
public class LdapConnectionPoolProducer {

  private static final Logger logger = LoggerFactory.getLogger(LdapConnectionPoolProducer.class);

  private final NetworkingConfigService networkingConfigService;
  private final ApplicationConfigService applicationConfigService;

  @Inject
  public LdapConnectionPoolProducer(
      NetworkingConfigService networkingConfigService,
      ApplicationConfigService applicationConfigService) {
    this.networkingConfigService = networkingConfigService;
    this.applicationConfigService = applicationConfigService;
  }

  @Produces
  @Singleton
  public LDAPConnectionPool ldapConnectionPool() throws LDAPException {
    String urls =
        required(
            networkingConfigService.get(NetworkingConfig.LDAP_URL).orElse(null),
            NetworkingConfig.LDAP_URL);
    String bindDn =
        required(
            applicationConfigService.get(ApplicationConfig.LDAP_USERNAME).orElse(null),
            ApplicationConfig.LDAP_USERNAME);
    String bindPassword =
        required(
            applicationConfigService.get(ApplicationConfig.LDAP_PASSWORD).orElse(null),
            ApplicationConfig.LDAP_PASSWORD);

    boolean startTls = startTls(urls);

    logger.info("Connecting to LDAP at {} as {} (StartTLS: {})", urls, bindDn, startTls);
    return newPool(urls, bindDn, bindPassword, startTls, LDAP_POOL_SIZE, LDAP_MAX_POOL_SIZE);
  }

  static LDAPConnectionPool newPool(
      String urls,
      String bindDn,
      String bindPassword,
      boolean startTls,
      int initialConnections,
      int maxConnections)
      throws LDAPException {
    return newPool(
        urls,
        bindDn,
        bindPassword,
        startTls,
        initialConnections,
        maxConnections,
        LDAP_RESPONSE_TIMEOUT_MILLIS,
        LDAP_POOL_MAX_WAIT_MILLIS);
  }

  static LDAPConnectionPool newPool(
      String urls,
      String bindDn,
      String bindPassword,
      boolean startTls,
      int initialConnections,
      int maxConnections,
      long responseTimeoutMillis,
      long maxWaitMillis)
      throws LDAPException {
    LDAPConnectionOptions options = new LDAPConnectionOptions();
    options.setConnectTimeoutMillis(LDAP_CONNECT_TIMEOUT_MILLIS);
    options.setResponseTimeoutMillis(responseTimeoutMillis);
    options.setAbandonOnTimeout(true);
    PostConnectProcessor postConnect =
        startTls ? new StartTLSPostConnectProcessor(LdapServers.sslContext()) : null;

    LDAPConnectionPool pool =
        new LDAPConnectionPool(
            LdapServers.from(urls, options),
            new SimpleBindRequest(bindDn, bindPassword),
            initialConnections,
            maxConnections,
            1,
            postConnect,
            false);
    pool.setCreateIfNecessary(false);
    pool.setMaxWaitTimeMillis(maxWaitMillis);
    pool.setHealthCheck(new ConnectionLossHealthCheck(LDAP_RESPONSE_TIMEOUT_MILLIS));
    pool.setHealthCheckIntervalMillis(LDAP_POOL_HEALTH_CHECK_INTERVAL_MILLIS);
    pool.setRetryFailedOperationsDueToInvalidConnections(true);
    return pool;
  }

  @Produces
  @Singleton
  @LdapMaster
  public LDAPConnectionPool ldapMasterConnectionPool(LDAPConnectionPool main) throws LDAPException {
    String masterUrls = networkingConfigService.get(NetworkingConfig.LDAP_MASTER_URL).orElse(null);
    String urls = networkingConfigService.get(NetworkingConfig.LDAP_URL).orElse(null);
    if (masterUrls == null || masterUrls.isBlank() || sameUrls(masterUrls, urls)) {
      return main;
    }
    String bindDn =
        required(
            applicationConfigService.get(ApplicationConfig.LDAP_USERNAME).orElse(null),
            ApplicationConfig.LDAP_USERNAME);
    String bindPassword =
        required(
            applicationConfigService.get(ApplicationConfig.LDAP_PASSWORD).orElse(null),
            ApplicationConfig.LDAP_PASSWORD);
    boolean startTls = startTls(masterUrls);

    logger.info("Connecting to the LDAP master at {} (StartTLS: {})", masterUrls, startTls);
    return newPool(
        masterUrls,
        bindDn,
        bindPassword,
        startTls,
        LDAP_MASTER_POOL_SIZE,
        LDAP_MASTER_MAX_POOL_SIZE);
  }

  public void close(@Disposes LDAPConnectionPool pool) {
    pool.close();
  }

  public void closeMaster(@Disposes @LdapMaster LDAPConnectionPool pool) {
    pool.close();
  }

  private boolean startTls(String urls) {
    return networkingConfigService
            .get(NetworkingConfig.LDAP_STARTTLS)
            .map(Boolean::parseBoolean)
            .orElse(false)
        && !LdapServers.isLdaps(urls);
  }

  private static boolean sameUrls(String first, String second) {
    return second != null
        && Arrays.equals(first.trim().split("[\\s,]+"), second.trim().split("[\\s,]+"));
  }

  private static String required(String value, String key) {
    if (value == null || value.isBlank()) {
      throw new IllegalStateException("Missing required config: " + key);
    }
    return value;
  }
}
