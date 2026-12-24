// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_POOL_MAX_WAIT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_POOL_SIZE;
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

  private static final long CAP = DEFAULT_LDAP_POOL_MAX_WAIT_MILLIS;

  private static Entry config(String url, String size, String timeout) {
    Entry entry = new Entry("cn=config,cn=zimbra");
    if (url != null) {
      entry.addAttribute(new Attribute("zimbraEphemeralBackendURL", url));
    }
    if (size != null) {
      entry.addAttribute(new Attribute("zimbraSSDBResourcePoolSize", size));
    }
    if (timeout != null) {
      entry.addAttribute(new Attribute("zimbraSSDBResourcePoolTimeout", timeout));
    }
    return entry;
  }

  private static EphemeralBackend from(String url) {
    return EphemeralBackend.from(config(url, null, null), CAP);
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
    assertThat(from(url))
        .isEqualTo(
            new Redis(host, port, DEFAULT_REDIS_POOL_SIZE, DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS));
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

  @ParameterizedTest
  @CsvSource(
      nullValues = "null",
      value = {"32, 32", "null, 8", "0, 8", "-1, 8", "abc, 8", "'', 8", "99999999999, 8"})
  void poolSizeIsUsedWhenPositiveElseTheBoundedDefault(String raw, int expected) {
    assertThat(((Redis) EphemeralBackend.from(config("redis://h", raw, null), CAP)).poolSize())
        .isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "null",
      value = {
        "500ms, 9223372036854775807, 500",
        "5, 9223372036854775807, 5000",
        "5s, 9223372036854775807, 5000",
        "2m, 9223372036854775807, 120000",
        "1h, 9223372036854775807, 3600000",
        "1d, 9223372036854775807, 86400000",
        "0010, 9223372036854775807, 10000",
        "null, 2000, 1000",
        "0, 2000, 1000",
        "0ms, 2000, 1000",
        "0s, 2000, 1000",
        "abc, 2000, 1000",
        "'', 2000, 1000",
        "-5, 2000, 1000",
        "'5 s', 2000, 1000",
        "5S, 2000, 1000",
        "5.5, 2000, 1000",
        "ms, 2000, 1000",
        "99999999999999999999, 2000, 1000",
        "9223372036854775807d, 2000, 1000",
        "2000ms, 2000, 2000",
        "300ms, 2000, 300",
        "1h, 2000, 2000",
        "null, 400, 400"
      })
  void timeoutFollowsMailboxGrammarAndIsCappedByTheLdapPoolWait(
      String raw, long poolWait, long expected) {
    Redis redis = (Redis) EphemeralBackend.from(config("redis://h", null, raw), poolWait);

    assertThat(redis.maxWaitMillis()).isEqualTo(expected);
  }
}
