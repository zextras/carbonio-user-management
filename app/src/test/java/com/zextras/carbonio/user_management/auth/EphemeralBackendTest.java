// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_LDAP_POOL_MAX_WAIT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_POOL_SIZE;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.REDIS_CONNECT_TIMEOUT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.REDIS_SOCKET_TIMEOUT_MILLIS;
import static org.assertj.core.api.Assertions.assertThat;

import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.auth.EphemeralBackend.Invalid;
import com.zextras.carbonio.user_management.auth.EphemeralBackend.Ldap;
import com.zextras.carbonio.user_management.auth.EphemeralBackend.Redis;
import com.zextras.carbonio.user_management.logging.LogCapture;
import java.util.Map;
import org.junit.jupiter.api.Test;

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

  @Test
  void anAbsentUrlMeansLdapLikeMailbox() {
    assertThat(from(null)).isInstanceOf(Ldap.class);
  }

  @Test
  void ldapSchemesSelectLdap() {
    assertThat(from("ldap://default")).isInstanceOf(Ldap.class);
    assertThat(from("ldap")).isInstanceOf(Ldap.class);
    assertThat(from("ldap://anything:1")).isInstanceOf(Ldap.class);
  }

  @Test
  void redisUsesHostAndPortOfTheUrl() {
    assertThat(from("redis://cache.example.com:6380"))
        .isEqualTo(
            new Redis(
                "cache.example.com",
                6380,
                DEFAULT_REDIS_POOL_SIZE,
                DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS));
  }

  @Test
  void aMissingPortMeans6379() {
    assertThat(((Redis) from("redis://cache.example.com")).port()).isEqualTo(6379);
  }

  @Test
  void anIpv6HostIsUsedWithoutBrackets() {
    Redis redis = (Redis) from("redis://[::1]:6381");

    assertThat(redis.host()).isEqualTo("::1");
    assertThat(redis.port()).isEqualTo(6381);
  }

  @Test
  void aUnknownSchemeIsInvalidAndNamesTheAttributeAndTheValue() {
    for (String url : new String[] {"memcached://host:11211", "", "http://host", "ssdb://h:1"}) {
      assertThat(from(url))
          .isInstanceOfSatisfying(
              Invalid.class,
              invalid ->
                  assertThat(invalid.reason())
                      .contains("zimbraEphemeralBackendURL")
                      .contains("'" + url + "'"));
    }
  }

  @Test
  void theSchemeIsCaseSensitiveLikeMailbox() {
    assertThat(from("LDAP://default")).isInstanceOf(Invalid.class);
    assertThat(from("Redis://host:6379")).isInstanceOf(Invalid.class);
  }

  @Test
  void aMalformedRedisUrlIsInvalid() {
    for (String url :
        new String[] {
          "redis",
          "redis:",
          "redis:host:6379",
          "redis://",
          "redis://:6379",
          "redis://host:abc",
          "redis://host:0",
          "redis://host:65536",
          "redis://host:-1",
          "redis://ho st:6379",
        }) {
      assertThat(from(url))
          .as(url)
          .isInstanceOfSatisfying(
              Invalid.class,
              invalid ->
                  assertThat(invalid.reason())
                      .contains("zimbraEphemeralBackendURL")
                      .contains("malformed")
                      .contains(url));
    }
  }

  @Test
  void theUserInfoOfAnInvalidUrlIsNotLogged() {
    Invalid invalid = (Invalid) from("redis://user:secret@:6379");

    assertThat(invalid.reason()).doesNotContain("secret").doesNotContain("user");
  }

  @Test
  void poolSizeAboveZeroIsUsed() {
    assertThat(((Redis) EphemeralBackend.from(config("redis://h", "32", null), CAP)).poolSize())
        .isEqualTo(32);
  }

  @Test
  void poolSizeZeroAbsentOrUnusableGivesTheBoundedDefault() {
    for (String size : new String[] {null, "0", "-1", "abc", "", "99999999999"}) {
      assertThat(((Redis) EphemeralBackend.from(config("redis://h", size, null), CAP)).poolSize())
          .as(String.valueOf(size))
          .isEqualTo(DEFAULT_REDIS_POOL_SIZE);
    }
  }

  @Test
  void aNonNumericPoolSizeLogsOneWarningNamingTheAttribute() {
    try (LogCapture log = new LogCapture()) {
      EphemeralBackend.from(config("redis://h", "abc", null), CAP);

      assertThat(log.lines())
          .filteredOn(line -> line.startsWith("WARN"))
          .singleElement()
          .asString()
          .contains("zimbraSSDBResourcePoolSize");
    }
  }

  @Test
  void durationsFollowMailboxGrammarAndUnitlessMeansSeconds() {
    Map<String, Long> expected =
        Map.ofEntries(
            Map.entry("500ms", 500L),
            Map.entry("5", 5_000L),
            Map.entry("5s", 5_000L),
            Map.entry("2m", 120_000L),
            Map.entry("1h", 3_600_000L),
            Map.entry("1d", 86_400_000L),
            Map.entry("0010", 10_000L));
    expected.forEach(
        (raw, millis) ->
            assertThat(
                    ((Redis) EphemeralBackend.from(config("redis://h", null, raw), Long.MAX_VALUE))
                        .maxWaitMillis())
                .as(raw)
                .isEqualTo(millis));
  }

  @Test
  void aZeroAbsentOrInvalidTimeoutGivesTheBoundedDefault() {
    for (String raw :
        new String[] {
          null,
          "0",
          "0ms",
          "0s",
          "abc",
          "",
          "-5",
          "5 s",
          "5S",
          "5.5",
          "ms",
          "99999999999999999999",
          "9223372036854775807d"
        }) {
      assertThat(
              ((Redis) EphemeralBackend.from(config("redis://h", null, raw), CAP)).maxWaitMillis())
          .as(String.valueOf(raw))
          .isEqualTo(DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS);
    }
  }

  @Test
  void anInvalidTimeoutLogsOneWarningButZeroAndAbsentDoNot() {
    try (LogCapture log = new LogCapture()) {
      EphemeralBackend.from(config("redis://h", null, "0"), CAP);
      EphemeralBackend.from(config("redis://h", null, null), CAP);
      assertThat(log.lines()).noneMatch(line -> line.startsWith("WARN"));

      EphemeralBackend.from(config("redis://h", null, "soon"), CAP);
      assertThat(log.lines())
          .filteredOn(line -> line.startsWith("WARN"))
          .singleElement()
          .asString()
          .contains("zimbraSSDBResourcePoolTimeout");
    }
  }

  @Test
  void aTimeoutAboveTheLdapPoolWaitIsCappedWithOneWarning() {
    try (LogCapture log = new LogCapture()) {
      Redis redis = (Redis) EphemeralBackend.from(config("redis://h", null, "1h"), CAP);

      assertThat(redis.maxWaitMillis()).isEqualTo(CAP);
      assertThat(log.lines())
          .filteredOn(line -> line.startsWith("WARN"))
          .singleElement()
          .asString()
          .contains("zimbraSSDBResourcePoolTimeout")
          .contains("capped");
    }
  }

  @Test
  void aTimeoutAtOrBelowTheCapIsUsedAsIs() {
    assertThat(
            ((Redis) EphemeralBackend.from(config("redis://h", null, "2000ms"), CAP))
                .maxWaitMillis())
        .isEqualTo(2000);
    assertThat(
            ((Redis) EphemeralBackend.from(config("redis://h", null, "300ms"), CAP))
                .maxWaitMillis())
        .isEqualTo(300);
  }

  @Test
  void theDefaultWaitNeverExceedsAMuchSmallerLdapPoolWait() {
    assertThat(
            ((Redis) EphemeralBackend.from(config("redis://h", null, null), 400)).maxWaitMillis())
        .isEqualTo(400);
  }

  @Test
  void theDefaultsAreBoundedAndNotAboveTheLdapPoolWait() {
    assertThat(DEFAULT_REDIS_POOL_SIZE).isBetween(1, 64);
    assertThat(DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS)
        .isPositive()
        .isLessThanOrEqualTo(DEFAULT_LDAP_POOL_MAX_WAIT_MILLIS);
    assertThat(REDIS_CONNECT_TIMEOUT_MILLIS).isPositive().isLessThanOrEqualTo(1_000);
    assertThat(REDIS_SOCKET_TIMEOUT_MILLIS).isPositive().isLessThanOrEqualTo(1_000);
  }
}
