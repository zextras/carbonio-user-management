package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.unboundid.ldap.sdk.SimpleBindRequest;
import com.unboundid.ldap.sdk.SingleServerSet;
import com.zextras.carbonio.user_management.testsupport.CountingLdap;
import com.zextras.carbonio.user_management.testsupport.Ports;
import com.zextras.carbonio.user_management.testsupport.ZimbraLdap;
import java.net.InetAddress;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class LdapAccessCheckTest {

  private static final String USER_MANAGEMENT_DN =
      "uid=carbonio-user-management,cn=appaccts,cn=zimbra";
  private static final String PASSWORD = "user-management-password";
  private static final String COS_ID = "zimbraId: e00428a1-0c00-11d9-836a-000d93afea2a";
  private static final String CONFIG_DN = "cn=config,cn=zimbra";

  @RegisterExtension
  final ZimbraLdap main =
      ZimbraLdap.standard()
          .configure(c -> c.addAdditionalBindCredentials(USER_MANAGEMENT_DN, PASSWORD));

  @RegisterExtension
  final ZimbraLdap master =
      ZimbraLdap.standard()
          .configure(c -> c.addAdditionalBindCredentials(USER_MANAGEMENT_DN, PASSWORD));

  @BeforeEach
  void setUp() {
    main.add("dn: cn=cos,cn=zimbra", "objectClass: organizationalRole", "cn: cos");
    master.add("dn: cn=cos,cn=zimbra", "objectClass: organizationalRole", "cn: cos");
  }

  private static void readable(ZimbraLdap server) {
    server.modify(
        CONFIG_DN,
        new Modification(ModificationType.ADD, "zimbraAuthTokenKey", "0:0123456789abcdef"));
    defaultCos(server, COS_ID);
  }

  private static void defaultCos(ZimbraLdap server, String... attributes) {
    String[] lines = new String[3 + attributes.length];
    lines[0] = "dn: cn=default,cn=cos,cn=zimbra";
    lines[1] = "objectClass: zimbraCOS";
    lines[2] = "cn: default";
    System.arraycopy(attributes, 0, lines, 3, attributes.length);
    server.add(lines);
  }

  private static LDAPConnectionPool pool(ZimbraLdap server, String password) throws Exception {
    return new LDAPConnectionPool(
        new SingleServerSet("127.0.0.1", server.port()),
        new SimpleBindRequest(USER_MANAGEMENT_DN, password),
        0,
        1,
        1,
        null,
        false);
  }

  @Test
  void passesWhenTheAuthTokenKeyAndTheDefaultCosAreReadable() throws Exception {
    readable(main);

    assertThatCode(() -> new LdapAccessCheck(pool(main, PASSWORD), USER_MANAGEMENT_DN).verify())
        .doesNotThrowAnyException();
  }

  static Stream<Arguments> hiddenAttributesOrEntries() {
    return Stream.of(
        Arguments.of(
            "the auth token key",
            true,
            false,
            true,
            USER_MANAGEMENT_DN
                + " cannot read zimbraAuthTokenKey of cn=config,cn=zimbra: the LDAP server lacks"
                + " the carbonio-user-management access rules of carbonio-directory-server"),
        Arguments.of(
            "the default COS id",
            true,
            true,
            false,
            USER_MANAGEMENT_DN + " cannot read zimbraId of cn=default,cn=cos,cn=zimbra"),
        Arguments.of(
            "the config entry",
            false,
            false,
            true,
            USER_MANAGEMENT_DN + " cannot read zimbraAuthTokenKey of cn=config,cn=zimbra"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("hiddenAttributesOrEntries")
  void aHiddenAttributeOrEntryFailsStartupNamingTheMissingRules(
      String hidden, boolean configEntry, boolean authTokenKey, boolean cosId, String message)
      throws Exception {
    if (!configEntry) {
      main.delete(CONFIG_DN);
    }
    if (authTokenKey) {
      main.modify(
          CONFIG_DN,
          new Modification(ModificationType.ADD, "zimbraAuthTokenKey", "0:0123456789abcdef"));
    }
    defaultCos(main, cosId ? new String[] {COS_ID} : new String[0]);

    assertThatThrownBy(() -> new LdapAccessCheck(pool(main, PASSWORD), USER_MANAGEMENT_DN).verify())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith(message);
  }

  enum Handle {
    MAIN,
    MASTER
  }

  @ParameterizedTest
  @EnumSource(Handle.class)
  void aRejectedPasswordPointsToTheCredentialsScript(Handle rejecting) throws Exception {
    readable(main);
    readable(master);
    LDAPConnectionPool mainPool =
        pool(main, rejecting == Handle.MAIN ? "stale-password" : PASSWORD);
    LdapAccessCheck check =
        rejecting == Handle.MAIN
            ? new LdapAccessCheck(mainPool, USER_MANAGEMENT_DN)
            : new LdapAccessCheck(mainPool, pool(master, "stale-password"), USER_MANAGEMENT_DN);

    assertThatThrownBy(check::verify)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(
            "LDAP "
                + (rejecting == Handle.MAIN ? "" : "master ")
                + "rejected the password of "
                + USER_MANAGEMENT_DN
                + ": run /usr/libexec/carbonio-user-management/ldap-credentials as root");
  }

  @Test
  void unreachableLdapFailsWithTheReadThatFailed() throws Exception {
    LDAPConnectionPool pool =
        new LDAPConnectionPool(
            new SingleServerSet("127.0.0.1", Ports.closedPort()),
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

  @Test
  void aSeparateMasterWithoutTheAccessRulesFailsStartup() throws Exception {
    readable(main);
    master.delete(CONFIG_DN);

    assertThatThrownBy(
            () ->
                new LdapAccessCheck(
                        pool(main, PASSWORD), pool(master, PASSWORD), USER_MANAGEMENT_DN)
                    .verify())
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(
            USER_MANAGEMENT_DN
                + " cannot read zimbraAuthTokenKey of cn=config,cn=zimbra: the LDAP master lacks"
                + " the carbonio-user-management access rules of carbonio-directory-server");
  }

  @Test
  void aMasterThatStartsAnsweringAfterStartupServesReloadsWithoutRestart() throws Exception {
    readable(main);
    int masterPort = Ports.closedPort();
    LDAPConnectionPool unreachable = unreachableMaster(masterPort);
    LdapAccessCheck check =
        new LdapAccessCheck(pool(main, PASSWORD), unreachable, USER_MANAGEMENT_DN);
    check.verify();
    LdapDirectory directory = new LdapDirectory(pool(main, PASSWORD), unreachable, "cn=zimbra");
    assertThatThrownBy(() -> directory.accountByIdFromMaster("id-1"))
        .isInstanceOf(DirectoryException.class);

    InMemoryDirectoryServer late = startMasterOn(masterPort);
    try {
      assertThat(directory.accountByIdFromMaster("id-1")).isPresent();
      assertThatCode(check::verify).doesNotThrowAnyException();
    } finally {
      late.shutDown(true);
      unreachable.close();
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
    readable(main);
    CountingLdap counting = new CountingLdap(pool(main, PASSWORD));

    new LdapAccessCheck(counting.ldap(), counting.ldap(), USER_MANAGEMENT_DN).verify();

    assertThat(counting.reads())
        .containsExactly("cn=config,cn=zimbra", LdapAccessCheck.DEFAULT_COS_DN);
  }

  @Test
  void aSeparateMasterIsReadWithTheSameTwoReadsAsTheMain() throws Exception {
    readable(main);
    readable(master);
    CountingLdap mainReads = new CountingLdap(pool(main, PASSWORD));
    CountingLdap masterReads = new CountingLdap(pool(master, PASSWORD));

    new LdapAccessCheck(mainReads.ldap(), masterReads.ldap(), USER_MANAGEMENT_DN).verify();

    assertThat(mainReads.reads())
        .containsExactly("cn=config,cn=zimbra", LdapAccessCheck.DEFAULT_COS_DN);
    assertThat(masterReads.reads())
        .containsExactly("cn=config,cn=zimbra", LdapAccessCheck.DEFAULT_COS_DN);
  }
}
