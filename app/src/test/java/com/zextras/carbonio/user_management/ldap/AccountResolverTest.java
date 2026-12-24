package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Entry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AccountResolverTest {

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "uid=foo,ou=people,dc=example,dc=com|foo@example.com",
        "uid=zimbra,cn=admins,cn=zimbra|zimbra",
        "cn=group,ou=people,dc=a,dc=b|group@a.b",
        "uid=foo\\;bar,ou=people,dc=example,dc=com|foo;bar@example.com",
        "uid=a\\2Bb,dc=example,dc=com|a+b@example.com",
        "uid=foo,cn=bar,dc=example,dc=com|foo@example.com"
      })
  void theFirstRdnAndTheDomainComponentsMapToTheAddress(String dn, String expected) {
    assertThat(AccountResolver.dnToEmail(dn)).isEqualTo(expected);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "ou=people,uid=foo,dc=example,dc=com",
        "ou=people,dc=example,dc=com",
        "dc=example,dc=com"
      })
  void unmappableDnsFail(String dn) {
    assertThatThrownBy(() -> AccountResolver.dnToEmail(dn))
        .isInstanceOf(DirectoryException.class)
        .hasMessage("Unable to map the dn to an email");
  }

  @Test
  void aNameThatCannotBeMappedNamesTheAccountIdAndNeverTheDn() {
    Entry entry =
        new Entry(
            "ou=people,uid=secret.person,dc=example,dc=com", new Attribute("zimbraId", "acc-1"));

    assertThatThrownBy(() -> AccountResolver.accountName(entry))
        .isInstanceOf(DirectoryException.class)
        .hasMessage("Unable to map the dn to an email of account acc-1");
  }
}
