package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.quarkus.extensions.bootstrap.NetworkingConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.NetworkingConfig;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LdapConnectionPoolProducerTest {

  @Test
  void unreachableLdapDoesNotFailPoolCreationAndReadsThrowDirectoryException() throws Exception {
    int closedPort = closedPort();
    NetworkingConfigService networking = mock(NetworkingConfigService.class);
    when(networking.get(NetworkingConfig.LDAP_URL))
        .thenReturn(Optional.of("ldap://127.0.0.1:" + closedPort));
    when(networking.get(NetworkingConfig.LDAP_STARTTLS)).thenReturn(Optional.empty());
    ApplicationConfigService application = mock(ApplicationConfigService.class);
    when(application.get(ApplicationConfig.LDAP_USERNAME))
        .thenReturn(Optional.of("uid=carbonio-user-management,cn=appaccts,cn=zimbra"));
    when(application.get(ApplicationConfig.LDAP_PASSWORD)).thenReturn(Optional.of("secret"));

    LdapConnectionPoolProducer producer = new LdapConnectionPoolProducer(networking, application);
    LDAPConnectionPool pool = producer.ldapConnectionPool();
    try {
      LdapDirectory directory = new LdapDirectory(pool, "dc=root");

      assertThatThrownBy(() -> directory.accountById("any")).isInstanceOf(DirectoryException.class);
      assertThatThrownBy(directory::config).isInstanceOf(DirectoryException.class);
    } finally {
      producer.close(pool);
    }
  }

  @Test
  void missingBindPasswordStaysAnIllegalStateException() {
    LdapConnectionPoolProducer producer =
        producerWithCredentials(
            Optional.of("uid=carbonio-user-management,cn=appaccts,cn=zimbra"), Optional.empty());

    assertThatThrownBy(producer::ldapConnectionPool)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(ApplicationConfig.LDAP_PASSWORD);
  }

  @Test
  void missingBindDnIsAnIllegalStateExceptionInsteadOfTheAdminIdentity() {
    LdapConnectionPoolProducer producer =
        producerWithCredentials(Optional.empty(), Optional.of("secret"));

    assertThatThrownBy(producer::ldapConnectionPool)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(ApplicationConfig.LDAP_USERNAME);
  }

  private static LdapConnectionPoolProducer producerWithCredentials(
      Optional<String> username, Optional<String> password) {
    NetworkingConfigService networking = mock(NetworkingConfigService.class);
    when(networking.get(NetworkingConfig.LDAP_URL)).thenReturn(Optional.of("ldap://127.0.0.1:1"));
    ApplicationConfigService application = mock(ApplicationConfigService.class);
    when(application.get(ApplicationConfig.LDAP_USERNAME)).thenReturn(username);
    when(application.get(ApplicationConfig.LDAP_PASSWORD)).thenReturn(password);
    return new LdapConnectionPoolProducer(networking, application);
  }

  private static int closedPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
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
    return new LdapConnectionPoolProducer(networking, application);
  }

  @Test
  void theMainPoolIsTheMasterPoolWhenNoMasterUrlIsConfigured() throws Exception {
    LdapConnectionPoolProducer producer = producerWithUrls("ldap://127.0.0.1:1", null);
    LDAPConnectionPool main = producer.ldapConnectionPool();
    try {
      assertThat(producer.ldapMasterConnectionPool(main)).isSameAs(main);
    } finally {
      main.close();
    }
  }

  @Test
  void theMainPoolIsTheMasterPoolWhenTheMasterUrlIsTheSame() throws Exception {
    LdapConnectionPoolProducer producer =
        producerWithUrls(
            "ldap://127.0.0.1:1 ldap://127.0.0.1:2", "ldap://127.0.0.1:1  ldap://127.0.0.1:2");
    LDAPConnectionPool main = producer.ldapConnectionPool();
    try {
      assertThat(producer.ldapMasterConnectionPool(main)).isSameAs(main);
    } finally {
      main.close();
    }
  }

  @Test
  void aDifferentMasterUrlGetsItsOwnPoolOfOneConnectionWithTheSameOptions() throws Exception {
    LdapConnectionPoolProducer producer =
        producerWithUrls("ldap://127.0.0.1:1", "ldap://127.0.0.1:2");
    LDAPConnectionPool main = producer.ldapConnectionPool();
    LDAPConnectionPool master = producer.ldapMasterConnectionPool(main);
    try {
      assertThat(master).isNotSameAs(main);
      assertThat(main.getMaximumAvailableConnections()).isEqualTo(5);
      assertThat(master.getMaximumAvailableConnections()).isEqualTo(1);
      for (LDAPConnectionPool pool : new LDAPConnectionPool[] {main, master}) {
        assertThat(pool.getCreateIfNecessary()).isFalse();
        assertThat(pool.getMaxWaitTimeMillis()).isEqualTo(10_000);
        assertThat(pool.getHealthCheckIntervalMillis()).isEqualTo(30_000);
        assertThat(pool.getHealthCheck())
            .isInstanceOfSatisfying(
                ConnectionLossHealthCheck.class,
                check -> assertThat(check.maxResponseTimeMillis()).isEqualTo(30_000));
        assertThat(pool.retryFailedOperationsDueToInvalidConnections()).isTrue();
      }
    } finally {
      master.close();
      main.close();
    }
  }
}
