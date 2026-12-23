package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class AccountResolverTest {

  @Test
  void mapsUidAndDomainComponents() {
    assertThat(AccountResolver.dnToEmail("uid=foo,ou=people,dc=example,dc=com"))
        .isEqualTo("foo@example.com");
  }

  @Test
  void withoutDomainComponentsTheLocalPartIsReturnedAlone() {
    assertThat(AccountResolver.dnToEmail("uid=zimbra,cn=admins,cn=zimbra")).isEqualTo("zimbra");
  }

  @Test
  void aCnFirstRdnIsAcceptedAsAlternate() {
    assertThat(AccountResolver.dnToEmail("cn=group,ou=people,dc=a,dc=b")).isEqualTo("group@a.b");
  }

  @Test
  void unescapesRdnValues() {
    assertThat(AccountResolver.dnToEmail("uid=foo\\;bar,ou=people,dc=example,dc=com"))
        .isEqualTo("foo;bar@example.com");
    assertThat(AccountResolver.dnToEmail("uid=a\\2Bb,dc=example,dc=com"))
        .isEqualTo("a+b@example.com");
  }

  @Test
  void theLocalPartComesOnlyFromTheFirstRdn() {
    assertThatThrownBy(() -> AccountResolver.dnToEmail("ou=people,uid=foo,dc=example,dc=com"))
        .isInstanceOf(DirectoryException.class);
  }

  @Test
  void anUnsupportedFirstRdnFails() {
    assertThatThrownBy(() -> AccountResolver.dnToEmail("ou=people,dc=example,dc=com"))
        .isInstanceOf(DirectoryException.class)
        .hasMessageContaining("ou=people,dc=example,dc=com");
    assertThatThrownBy(() -> AccountResolver.dnToEmail("dc=example,dc=com"))
        .isInstanceOf(DirectoryException.class);
  }

  @Test
  void aFirstRdnWithUidWinsOverLaterCn() {
    assertThat(AccountResolver.dnToEmail("uid=foo,cn=bar,dc=example,dc=com"))
        .isEqualTo("foo@example.com");
  }
}
