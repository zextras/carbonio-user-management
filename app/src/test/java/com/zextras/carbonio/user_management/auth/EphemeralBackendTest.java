// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.auth.EphemeralBackend.Invalid;
import com.zextras.carbonio.user_management.auth.EphemeralBackend.Ldap;
import com.zextras.carbonio.user_management.auth.EphemeralBackend.Redis;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class EphemeralBackendTest {

  private static EphemeralBackend from(String url) {
    Entry entry = new Entry("cn=config,cn=zimbra");
    if (url != null) {
      entry.addAttribute(new Attribute("zimbraEphemeralBackendURL", url));
    }
    return EphemeralBackend.from(entry);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"ldap://default", "ldap", "ldap://anything:1"})
  void ldapIsSelectedForAnAbsentOrLdapUrl(String url) {
    assertThat(from(url)).isInstanceOf(Ldap.class);
  }

  @ParameterizedTest
  @CsvSource({
    "redis://cache.example.com:6380, cache.example.com, 6380",
    "redis://cache.example.com, cache.example.com, 6379",
    "redis://[::1]:6381, ::1, 6381"
  })
  void redisTakesHostAndPortFromTheUrl(String url, String host, int port) {
    assertThat(from(url)).isEqualTo(new Redis(host, port));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "memcached://host:11211",
        "",
        "http://host",
        "ssdb://h:1",
        "LDAP://default",
        "Redis://host:6379"
      })
  void anUnknownOrMiscasedSchemeIsInvalidAndNamesTheAttributeAndTheValue(String url) {
    assertThat(from(url))
        .isInstanceOfSatisfying(
            Invalid.class,
            invalid ->
                assertThat(invalid.reason())
                    .contains("zimbraEphemeralBackendURL")
                    .contains("'" + url + "'"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "redis",
        "redis:",
        "redis:host:6379",
        "redis://",
        "redis://:6379",
        "redis://host:abc",
        "redis://host:0",
        "redis://host:65536",
        "redis://host:-1",
        "redis://ho st:6379"
      })
  void aMalformedRedisUrlIsInvalid(String url) {
    assertThat(from(url))
        .isInstanceOfSatisfying(
            Invalid.class,
            invalid ->
                assertThat(invalid.reason())
                    .contains("zimbraEphemeralBackendURL")
                    .contains("malformed")
                    .contains(url));
  }

  @Test
  void theUserInfoOfAnInvalidUrlIsNotLogged() {
    Invalid invalid = (Invalid) from("redis://user:secret@:6379");

    assertThat(invalid.reason()).doesNotContain("secret").doesNotContain("user");
  }
}
