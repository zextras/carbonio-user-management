package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LdapDirectoryTest {

  private static final String BASE = "dc=root";

  private InMemoryDirectoryServer server;
  private LdapDirectory directory;

  @BeforeEach
  void setUp() throws Exception {
    InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig(BASE);
    config.setSchema(null);
    server = new InMemoryDirectoryServer(config);
    server.startListening();
    server.add("dn: " + BASE, "objectClass: domain", "dc: root");
    account("one", "id-1", "one@example.com");
    account("two", "id-2", "two@example.com");
    account("twin-a", "id-dup", "a@example.com");
    account("twin-b", "id-dup", "b@example.com");
    directory = new LdapDirectory(server.getConnectionPool(1), BASE);
  }

  @AfterEach
  void tearDown() {
    server.shutDown(true);
  }

  private void account(String uid, String id, String address) throws Exception {
    server.add(
        "dn: uid=" + uid + "," + BASE,
        "objectClass: zimbraAccount",
        "uid: " + uid,
        "zimbraId: " + id,
        "zimbraMailDeliveryAddress: " + address);
  }

  @Test
  void aSingleMatchIsReturned() {
    assertThat(directory.accountById("id-1")).isPresent();
    assertThat(directory.accountById("missing")).isEmpty();
  }

  @Test
  void twoEntriesWithTheSameIdAreAnError() {
    assertThatThrownBy(() -> directory.accountById("id-dup"))
        .isInstanceOf(AmbiguousMatchException.class);
  }

  @Test
  void twoEntriesWithTheSameAddressAreAnError() throws Exception {
    account("twin-c", "id-3", "a@example.com");

    assertThatThrownBy(() -> directory.accountByAddress("a@example.com"))
        .isInstanceOf(AmbiguousMatchException.class);
  }

  @Test
  void aBatchReturnsOneEntryPerRequestedId() {
    assertThat(directory.accountsByIds(List.of("id-1", "id-2", "absent"))).hasSize(2);
  }

  @Test
  void aBatchMatchingMoreEntriesThanIdsIsAnError() {
    assertThatThrownBy(() -> directory.accountsByIds(List.of("id-1", "id-dup")))
        .isInstanceOf(AmbiguousMatchException.class);
  }

  @Test
  void aBatchOfTheSameCountAsMatchesIsNotAnError() {
    assertThat(directory.accountsByIds(List.of("id-1", "id-2"))).hasSize(2);
  }

  @Test
  void aBatchWithADuplicatedIdIsAnErrorWhateverItsSize() {
    assertThatThrownBy(() -> directory.accountsByIds(List.of("id-dup", "absent")))
        .isInstanceOf(AmbiguousMatchException.class);
  }

  @Test
  void ambiguityMessagesNeverCarryTheAddress() throws Exception {
    account("twin-c", "id-3", "private.person@example.com");
    account("twin-d", "id-4", "private.person@example.com");

    assertThatThrownBy(() -> directory.accountByAddress("private.person@example.com"))
        .isInstanceOf(AmbiguousMatchException.class)
        .hasMessage("More than one entry matches account by address");
  }
}
