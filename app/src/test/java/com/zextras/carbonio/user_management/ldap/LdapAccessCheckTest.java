package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.SimpleBindRequest;
import com.unboundid.ldap.sdk.SingleServerSet;
import com.zextras.carbonio.user_management.logging.LogCapture;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LdapAccessCheckTest {

  private static final String USER_MANAGEMENT_DN =
      "uid=carbonio-user-management,cn=appaccts,cn=zimbra";
  private static final String PASSWORD = "user-management-password";

  private InMemoryDirectoryServer server;

  @BeforeEach
  void setUp() throws Exception {
    InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig("cn=zimbra");
    config.setSchema(null);
    config.addAdditionalBindCredentials(USER_MANAGEMENT_DN, PASSWORD);
    server = new InMemoryDirectoryServer(config);
    server.startListening();
    server.add("dn: cn=zimbra", "objectClass: organizationalRole", "cn: zimbra");
    server.add("dn: cn=cos,cn=zimbra", "objectClass: organizationalRole", "cn: cos");
  }

  @AfterEach
  void tearDown() {
    server.shutDown(true);
  }

  @Test
  void passesWhenTheAuthTokenKeyAndTheDefaultCosAreReadable() throws Exception {
    config("zimbraAuthTokenKey: 0:0123456789abcdef");
    defaultCos("zimbraId: e00428a1-0c00-11d9-836a-000d93afea2a");

    assertThatCode(() -> check(PASSWORD).verify()).doesNotThrowAnyException();
  }

  @Test
  void hiddenAuthTokenKeyNamesTheMissingDirectoryServerRules() throws Exception {
    config();
    defaultCos("zimbraId: e00428a1-0c00-11d9-836a-000d93afea2a");

    assertThatThrownBy(() -> check(PASSWORD).verify())
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(
            USER_MANAGEMENT_DN
                + " cannot read zimbraAuthTokenKey of cn=config,cn=zimbra: the LDAP server lacks"
                + " the carbonio-user-management access rules of carbonio-directory-server");
  }

  @Test
  void hiddenCosIdFailsAsWhenLdapAnonDropsTheUserManagementClause() throws Exception {
    config("zimbraAuthTokenKey: 0:0123456789abcdef");
    defaultCos();

    assertThatThrownBy(() -> check(PASSWORD).verify())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith(
            USER_MANAGEMENT_DN + " cannot read zimbraId of cn=default,cn=cos,cn=zimbra");
  }

  @Test
  void invisibleConfigEntryFails() {
    assertThatThrownBy(() -> check(PASSWORD).verify())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith(
            USER_MANAGEMENT_DN + " cannot read zimbraAuthTokenKey of cn=config,cn=zimbra");
  }

  @Test
  void rejectedPasswordPointsToTheCredentialsScript() throws Exception {
    config("zimbraAuthTokenKey: 0:0123456789abcdef");
    defaultCos("zimbraId: e00428a1-0c00-11d9-836a-000d93afea2a");

    assertThatThrownBy(() -> check("stale-password").verify())
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(
            "LDAP rejected the password of "
                + USER_MANAGEMENT_DN
                + ": run /usr/libexec/carbonio-user-management/ldap-credentials as root");
  }

  @Test
  void unreachableLdapFailsWithTheReadThatFailed() throws Exception {
    LDAPConnectionPool pool =
        new LDAPConnectionPool(
            new SingleServerSet("127.0.0.1", freePort()),
            new SimpleBindRequest(USER_MANAGEMENT_DN, PASSWORD),
            0,
            1,
            1,
            null,
            false);

    assertThatThrownBy(() -> new LdapAccessCheck(pool, USER_MANAGEMENT_DN).verify())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith(
            "Cannot read cn=config,cn=zimbra from LDAP as " + USER_MANAGEMENT_DN + ": ");
  }

  private LdapAccessCheck check(String password) throws Exception {
    return new LdapAccessCheck(pool(server, password), USER_MANAGEMENT_DN);
  }

  private static LDAPConnectionPool pool(InMemoryDirectoryServer target, String password)
      throws Exception {
    return new LDAPConnectionPool(
        new SingleServerSet("127.0.0.1", target.getListenPort()),
        new SimpleBindRequest(USER_MANAGEMENT_DN, password),
        0,
        1,
        1,
        null,
        false);
  }

  private InMemoryDirectoryServer startMaster(boolean readable) throws Exception {
    InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig("cn=zimbra");
    config.setSchema(null);
    config.addAdditionalBindCredentials(USER_MANAGEMENT_DN, PASSWORD);
    InMemoryDirectoryServer master = new InMemoryDirectoryServer(config);
    master.startListening();
    master.add("dn: cn=zimbra", "objectClass: organizationalRole", "cn: zimbra");
    master.add("dn: cn=cos,cn=zimbra", "objectClass: organizationalRole", "cn: cos");
    if (readable) {
      master.add(
          "dn: cn=config,cn=zimbra",
          "objectClass: zimbraGlobalConfig",
          "cn: config",
          "zimbraAuthTokenKey: 0:0123456789abcdef");
      master.add(
          "dn: cn=default,cn=cos,cn=zimbra",
          "objectClass: zimbraCOS",
          "cn: default",
          "zimbraId: e00428a1-0c00-11d9-836a-000d93afea2a");
    }
    return master;
  }

  private void readableMain() throws Exception {
    config("zimbraAuthTokenKey: 0:0123456789abcdef");
    defaultCos("zimbraId: e00428a1-0c00-11d9-836a-000d93afea2a");
  }

  @Test
  void aSeparateMasterThatIsReadablePasses() throws Exception {
    readableMain();
    InMemoryDirectoryServer master = startMaster(true);
    try {
      assertThatCode(
              () ->
                  new LdapAccessCheck(
                          pool(server, PASSWORD), pool(master, PASSWORD), USER_MANAGEMENT_DN)
                      .verify())
          .doesNotThrowAnyException();
    } finally {
      master.shutDown(true);
    }
  }

  @Test
  void aSeparateMasterWithoutTheAccessRulesFailsStartup() throws Exception {
    readableMain();
    InMemoryDirectoryServer master = startMaster(false);
    try {
      assertThatThrownBy(
              () ->
                  new LdapAccessCheck(
                          pool(server, PASSWORD), pool(master, PASSWORD), USER_MANAGEMENT_DN)
                      .verify())
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              USER_MANAGEMENT_DN
                  + " cannot read zimbraAuthTokenKey of cn=config,cn=zimbra: the LDAP master lacks"
                  + " the carbonio-user-management access rules of carbonio-directory-server");
    } finally {
      master.shutDown(true);
    }
  }

  @Test
  void aSeparateMasterRejectingThePasswordPointsToTheCredentialsScript() throws Exception {
    readableMain();
    InMemoryDirectoryServer master = startMaster(true);
    try {
      assertThatThrownBy(
              () ->
                  new LdapAccessCheck(
                          pool(server, PASSWORD),
                          pool(master, "stale-password"),
                          USER_MANAGEMENT_DN)
                      .verify())
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              "LDAP master rejected the password of "
                  + USER_MANAGEMENT_DN
                  + ": run /usr/libexec/carbonio-user-management/ldap-credentials as root");
    } finally {
      master.shutDown(true);
    }
  }

  @Test
  void anUnreachableMasterLogsOneErrorAndLetsStartupContinue() throws Exception {
    readableMain();
    LDAPConnectionPool unreachable = unreachableMaster(freePort());

    try (LogCapture logs = new LogCapture()) {
      assertThatCode(
              () ->
                  new LdapAccessCheck(pool(server, PASSWORD), unreachable, USER_MANAGEMENT_DN)
                      .verify())
          .doesNotThrowAnyException();

      List<String> errors = logs.lines().stream().filter(l -> l.startsWith("ERROR")).toList();
      assertThat(errors).hasSize(1);
      assertThat(errors.getFirst())
          .contains("LDAP master is unreachable at startup")
          .contains("starting on ldap_url")
          .contains("424");
    }
  }

  @Test
  void aMasterThatStartsAnsweringAfterStartupServesReloadsWithoutRestart() throws Exception {
    readableMain();
    int masterPort = freePort();
    LDAPConnectionPool master = unreachableMaster(masterPort);
    LdapAccessCheck check = new LdapAccessCheck(pool(server, PASSWORD), master, USER_MANAGEMENT_DN);
    check.verify();
    LdapDirectory directory = new LdapDirectory(pool(server, PASSWORD), master, "cn=zimbra");
    assertThatThrownBy(() -> directory.accountByIdFromMaster("id-1"))
        .isInstanceOf(DirectoryException.class);

    InMemoryDirectoryServer late = startMasterOn(masterPort);
    try {
      assertThat(directory.accountByIdFromMaster("id-1")).isPresent();
      assertThatCode(check::verify).doesNotThrowAnyException();
    } finally {
      late.shutDown(true);
      master.close();
    }
  }

  private static LDAPConnectionPool unreachableMaster(int port) throws Exception {
    return LdapConnectionPoolProducer.newPool(
        "ldap://127.0.0.1:" + port,
        USER_MANAGEMENT_DN,
        PASSWORD,
        false,
        1,
        new LdapSettings(1, 300, 300, 300));
  }

  private static InMemoryDirectoryServer startMasterOn(int port) throws Exception {
    InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig("cn=zimbra");
    config.setSchema(null);
    config.addAdditionalBindCredentials(USER_MANAGEMENT_DN, PASSWORD);
    config.setListenerConfigs(
        InMemoryListenerConfig.createLDAPConfig(
            "master", InetAddress.getLoopbackAddress(), port, null));
    InMemoryDirectoryServer late = new InMemoryDirectoryServer(config);
    late.startListening();
    late.add("dn: cn=zimbra", "objectClass: organizationalRole", "cn: zimbra");
    late.add("dn: cn=cos,cn=zimbra", "objectClass: organizationalRole", "cn: cos");
    late.add(
        "dn: cn=config,cn=zimbra",
        "objectClass: zimbraGlobalConfig",
        "cn: config",
        "zimbraAuthTokenKey: 0:0123456789abcdef");
    late.add(
        "dn: cn=default,cn=cos,cn=zimbra",
        "objectClass: zimbraCOS",
        "cn: default",
        "zimbraId: e00428a1-0c00-11d9-836a-000d93afea2a");
    late.add(
        "dn: uid=one,cn=zimbra",
        "objectClass: zimbraAccount",
        "uid: one",
        "zimbraId: id-1",
        "zimbraMailDeliveryAddress: one@example.com");
    return late;
  }

  @Test
  void whenTheMasterIsTheMainPoolItIsNotCheckedASecondTime() throws Exception {
    readableMain();
    CountingLdap counting = new CountingLdap(pool(server, PASSWORD));

    new LdapAccessCheck(counting.ldap(), counting.ldap(), USER_MANAGEMENT_DN).verify();

    assertThat(counting.reads())
        .containsExactly("cn=config,cn=zimbra", LdapAccessCheck.DEFAULT_COS_DN);
  }

  @Test
  void aSeparateMasterIsReadWithTheSameTwoReadsAsTheMain() throws Exception {
    readableMain();
    InMemoryDirectoryServer master = startMaster(true);
    try {
      CountingLdap main = new CountingLdap(pool(server, PASSWORD));
      CountingLdap separate = new CountingLdap(pool(master, PASSWORD));

      new LdapAccessCheck(main.ldap(), separate.ldap(), USER_MANAGEMENT_DN).verify();

      assertThat(main.reads())
          .containsExactly("cn=config,cn=zimbra", LdapAccessCheck.DEFAULT_COS_DN);
      assertThat(separate.reads())
          .containsExactly("cn=config,cn=zimbra", LdapAccessCheck.DEFAULT_COS_DN);
    } finally {
      master.shutDown(true);
    }
  }

  private void config(String... attributes) throws Exception {
    add("dn: cn=config,cn=zimbra", "objectClass: zimbraGlobalConfig", "cn: config", attributes);
  }

  private void defaultCos(String... attributes) throws Exception {
    add("dn: cn=default,cn=cos,cn=zimbra", "objectClass: zimbraCOS", "cn: default", attributes);
  }

  private void add(String dn, String objectClass, String cn, String... attributes)
      throws Exception {
    String[] lines = new String[3 + attributes.length];
    lines[0] = dn;
    lines[1] = objectClass;
    lines[2] = cn;
    System.arraycopy(attributes, 0, lines, 3, attributes.length);
    server.add(lines);
  }

  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }
}
