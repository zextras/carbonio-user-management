package com.zextras.carbonio.user_management.ldap;

import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zextras.carbonio.user_management.testsupport.ZimbraLdap;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class LdapDirectoryTest {


  @RegisterExtension final ZimbraLdap zimbra = ZimbraLdap.rootOnly();
  private LdapDirectory directory;

  @BeforeEach
  void setUp() throws Exception {
    account("one", "id-1", "one@example.com");
    account("two", "id-2", "two@example.com");
    account("twin-a", "id-dup", "a@example.com");
    account("twin-b", "id-dup", "b@example.com");
    directory = new LdapDirectory(zimbra.pool(1), BASE);
  }

  private void account(String uid, String id, String address) {
    zimbra.account(uid, id, "zimbraMailDeliveryAddress: " + address);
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
