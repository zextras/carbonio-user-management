package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.SingleServerSet;
import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.quarkus.extensions.bootstrap.NetworkingConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.NetworkingConfig;
import com.zextras.carbonio.user_management.testsupport.Ports;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class LdapConnectionPoolProducerTest {

  @Test
  void unreachableLdapDoesNotFailPoolCreationAndReadsThrowDirectoryException() throws Exception {
    int closedPort = Ports.closedPort();
    NetworkingConfigService networking = mock(NetworkingConfigService.class);
    when(networking.get(NetworkingConfig.LDAP_URL))
        .thenReturn(Optional.of("ldap://127.0.0.1:" + closedPort));
    when(networking.get(NetworkingConfig.LDAP_STARTTLS)).thenReturn(Optional.empty());
    ApplicationConfigService application = mock(ApplicationConfigService.class);
    when(application.get(ApplicationConfig.LDAP_USERNAME))
        .thenReturn(Optional.of("uid=carbonio-user-management,cn=appaccts,cn=zimbra"));
    when(application.get(ApplicationConfig.LDAP_PASSWORD)).thenReturn(Optional.of("secret"));

    LdapConnectionPoolProducer producer =
        new LdapConnectionPoolProducer(networking, application, LdapSettings.defaults());
    LDAPConnectionPool pool = producer.ldapConnectionPool();
    try {
      LdapDirectory directory = new LdapDirectory(pool, "dc=root");

      assertThatThrownBy(() -> directory.accountById("any")).isInstanceOf(DirectoryException.class);
      assertThatThrownBy(directory::config).isInstanceOf(DirectoryException.class);
    } finally {
      producer.close(pool);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {ApplicationConfig.LDAP_USERNAME, ApplicationConfig.LDAP_PASSWORD})
  void aMissingBindDnOrPasswordIsAnIllegalStateException(String missing) {
    Optional<String> username =
        ApplicationConfig.LDAP_USERNAME.equals(missing)
            ? Optional.empty()
            : Optional.of("uid=carbonio-user-management,cn=appaccts,cn=zimbra");
    Optional<String> password =
        ApplicationConfig.LDAP_PASSWORD.equals(missing) ? Optional.empty() : Optional.of("secret");
    LdapConnectionPoolProducer producer = producerWithCredentials(username, password);

    assertThatThrownBy(producer::ldapConnectionPool)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(missing);
  }

  @ParameterizedTest
  @CsvSource({"true, false", "false, true"})
  void startTlsIsNegotiatedOnEveryConnectionOnlyWhenConfigured(String startTls, boolean connects)
      throws Exception {
    InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig("dc=root");
    config.addAdditionalBindCredentials("cn=admin", "secret");
    InMemoryDirectoryServer server = new InMemoryDirectoryServer(config);
    server.startListening();
    try {
      NetworkingConfigService networking = mock(NetworkingConfigService.class);
      when(networking.get(NetworkingConfig.LDAP_URL))
          .thenReturn(Optional.of("ldap://127.0.0.1:" + server.getListenPort()));
      when(networking.get(NetworkingConfig.LDAP_STARTTLS)).thenReturn(Optional.of(startTls));
      ApplicationConfigService application = mock(ApplicationConfigService.class);
      when(application.get(ApplicationConfig.LDAP_USERNAME)).thenReturn(Optional.of("cn=admin"));
      when(application.get(ApplicationConfig.LDAP_PASSWORD)).thenReturn(Optional.of("secret"));
      LdapConnectionPoolProducer producer =
          new LdapConnectionPoolProducer(networking, application, LdapSettings.defaults());
      LDAPConnectionPool pool = producer.ldapConnectionPool();
      try {
        if (connects) {
          assertThat(pool.getRootDSE()).isNotNull();
        } else {
          assertThatThrownBy(pool::getRootDSE).isInstanceOf(LDAPException.class);
        }
      } finally {
        pool.close();
      }
    } finally {
      server.shutDown(true);
    }
  }

  private static LdapConnectionPoolProducer producerWithCredentials(
      Optional<String> username, Optional<String> password) {
    NetworkingConfigService networking = mock(NetworkingConfigService.class);
    when(networking.get(NetworkingConfig.LDAP_URL)).thenReturn(Optional.of("ldap://127.0.0.1:1"));
    ApplicationConfigService application = mock(ApplicationConfigService.class);
    when(application.get(ApplicationConfig.LDAP_USERNAME)).thenReturn(username);
    when(application.get(ApplicationConfig.LDAP_PASSWORD)).thenReturn(password);
    return new LdapConnectionPoolProducer(networking, application, LdapSettings.defaults());
  }

  private static LdapConnectionPoolProducer producerWithUrls(String url, String masterUrl) {
    NetworkingConfigService networking = mock(NetworkingConfigService.class);
    when(networking.get(NetworkingConfig.LDAP_URL)).thenReturn(Optional.of(url));
    when(networking.get(NetworkingConfig.LDAP_MASTER_URL))
        .thenReturn(Optional.ofNullable(masterUrl));
    when(networking.get(NetworkingConfig.LDAP_STARTTLS)).thenReturn(Optional.empty());
    ApplicationConfigService application = mock(ApplicationConfigService.class);
    when(application.get(ApplicationConfig.LDAP_USERNAME))
        .thenReturn(Optional.of("uid=carbonio-user-management,cn=appaccts,cn=zimbra"));
    when(application.get(ApplicationConfig.LDAP_PASSWORD)).thenReturn(Optional.of("secret"));
    return new LdapConnectionPoolProducer(networking, application, LdapSettings.defaults());
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {"ldap://127.0.0.1:1 ldap://127.0.0.1:2", "ldap://127.0.0.1:1  ldap://127.0.0.1:2"})
  void theMainPoolIsTheMasterPoolWhenTheMasterUrlIsAbsentOrTheSame(String masterUrl)
      throws Exception {
    LdapConnectionPoolProducer producer =
        producerWithUrls("ldap://127.0.0.1:1 ldap://127.0.0.1:2", masterUrl);
    LDAPConnectionPool main = producer.ldapConnectionPool();
    try {
      assertThat(producer.ldapMasterConnectionPool(main)).isSameAs(main);
    } finally {
      main.close();
    }
  }

  private static LdapConnectionPoolProducer producerWithSettings(
      String url, String masterUrl, LdapSettings settings) {
    NetworkingConfigService networking = mock(NetworkingConfigService.class);
    when(networking.get(NetworkingConfig.LDAP_URL)).thenReturn(Optional.of(url));
    when(networking.get(NetworkingConfig.LDAP_MASTER_URL))
        .thenReturn(Optional.ofNullable(masterUrl));
    ApplicationConfigService application = mock(ApplicationConfigService.class);
    when(application.get(ApplicationConfig.LDAP_USERNAME))
        .thenReturn(Optional.of("uid=carbonio-user-management,cn=appaccts,cn=zimbra"));
    when(application.get(ApplicationConfig.LDAP_PASSWORD)).thenReturn(Optional.of("secret"));
    return new LdapConnectionPoolProducer(networking, application, settings);
  }

  private static LDAPConnectionOptions options(LDAPConnectionPool pool) {
    return ((SingleServerSet) pool.getServerSet()).getConnectionOptions();
  }

  @Test
  void theConfiguredValuesReachTheMainPoolAndTheMasterPoolKeepsSizeOne() throws Exception {
    LdapSettings settings = new LdapSettings(8, 750, 1_234, 4_321);
    LdapConnectionPoolProducer producer =
        producerWithSettings("ldap://127.0.0.1:1", "ldap://127.0.0.1:2", settings);
    LDAPConnectionPool main = producer.ldapConnectionPool();
    LDAPConnectionPool master = producer.ldapMasterConnectionPool(main);
    try {
      assertThat(main.getMaximumAvailableConnections()).isEqualTo(8);
      assertThat(master).isNotSameAs(main);
      assertThat(master.getMaximumAvailableConnections()).isEqualTo(1);
      for (LDAPConnectionPool pool : new LDAPConnectionPool[] {main, master}) {
        assertThat(pool.getCreateIfNecessary()).isFalse();
        assertThat(pool.getHealthCheck())
            .isInstanceOfSatisfying(
                ConnectionLossHealthCheck.class,
                check -> assertThat(check.maxResponseTimeMillis()).isEqualTo(30_000));
        assertThat(pool.retryFailedOperationsDueToInvalidConnections()).isTrue();
        assertThat(pool.getMaxWaitTimeMillis()).isEqualTo(750);
        assertThat(options(pool).getConnectTimeoutMillis()).isEqualTo(1_234);
        assertThat(options(pool).getResponseTimeoutMillis()).isEqualTo(4_321);
        assertThat(options(pool).abandonOnTimeout()).isTrue();
        assertThat(pool.getHealthCheckIntervalMillis()).isEqualTo(30_000);
      }
    } finally {
      master.close();
      main.close();
    }
  }
}
