// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.rest;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.zextras.carbonio.user_management.BaseIT;
import com.zextras.carbonio.user_management.MailboxStackTestResource;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusIntegrationTest;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

@QuarkusIntegrationTest
@WithTestResource(MailboxStackTestResource.class)
class MetricsIT extends BaseIT {

  private static final Pattern SAMPLE =
      Pattern.compile(
          "^([a-zA-Z_:][a-zA-Z0-9_:]*)(\\{((?:[^}\"]|\"[^\"]*\")*)\\})? (\\S+)$",
          Pattern.MULTILINE);
  private static final Pattern LABEL = Pattern.compile("([a-zA-Z_][a-zA-Z0-9_]*)=\"([^\"]*)\"");

  @Test
  void scrapeExposesTheUserManagementContractWithTheServiceTag() {
    String body = scrape();

    assertThat(body).contains("service=\"carbonio-user-management\"");
    for (String operation : new String[] {"myself", "id", "email", "batch"}) {
      for (String outcome : new String[] {"success", "rejected", "io_error", "timeout"}) {
        assertThat(
                value(
                    body,
                    "carbonio_user_management_mailbox_calls_seconds_count",
                    "operation",
                    operation,
                    "outcome",
                    outcome))
            .isNotNull();
      }
      for (String result : new String[] {"hit", "miss"}) {
        assertThat(
                value(
                    body,
                    "carbonio_user_management_cache_lookups_total",
                    "operation",
                    operation,
                    "result",
                    result))
            .isNotNull();
      }
    }
    assertThat(
            value(
                body,
                "carbonio_user_management_cache_lookups_total",
                "operation",
                "myself",
                "result",
                "bypass"))
        .isNotNull();
    assertThat(body).doesNotContain("carbonio_usage_");
  }

  @Test
  void countersFollowRealCallsThroughMailbox() throws Exception {
    String token = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);
    String before = scrape();

    given().header("ZM_AUTH_TOKEN", token).get("/internal/users/myself").then().statusCode(200);
    given().header("ZM_AUTH_TOKEN", token).get("/internal/users/myself").then().statusCode(200);
    given()
        .header("ZM_AUTH_TOKEN", token)
        .queryParam("bypassCache", true)
        .get("/internal/users/myself")
        .then()
        .statusCode(200);
    given()
        .header("ZM_AUTH_TOKEN", "not-a-valid-token")
        .get("/internal/users/myself")
        .then()
        .statusCode(401);
    given().get("/internal/users/id/" + UUID.randomUUID()).then().statusCode(404);

    String after = scrape();
    assertThat(
            delta(
                before,
                after,
                "carbonio_user_management_cache_lookups_total",
                "myself",
                "result",
                "miss"))
        .isEqualTo(2);
    assertThat(
            delta(
                before,
                after,
                "carbonio_user_management_cache_lookups_total",
                "myself",
                "result",
                "hit"))
        .isEqualTo(1);
    assertThat(
            delta(
                before,
                after,
                "carbonio_user_management_cache_lookups_total",
                "myself",
                "result",
                "bypass"))
        .isEqualTo(1);
    assertThat(
            delta(
                before,
                after,
                "carbonio_user_management_mailbox_calls_seconds_count",
                "myself",
                "outcome",
                "success"))
        .isEqualTo(2);
    assertThat(
            delta(
                before,
                after,
                "carbonio_user_management_mailbox_calls_seconds_count",
                "myself",
                "outcome",
                "rejected"))
        .isEqualTo(1);
    assertThat(
            delta(
                before,
                after,
                "carbonio_user_management_mailbox_calls_seconds_count",
                "id",
                "outcome",
                "rejected"))
        .isEqualTo(1);
    assertThat(
            value(
                after,
                "http_server_requests_seconds_count",
                "uri",
                "/internal/users/myself",
                "status",
                "401"))
        .isNotNull();
  }

  private static double delta(
      String before, String after, String name, String operation, String key, String value) {
    return value(after, name, "operation", operation, key, value)
        - value(before, name, "operation", operation, key, value);
  }

  private static String scrape() {
    return given().get("/internal/metrics").then().statusCode(200).extract().asString();
  }

  private static Double value(String body, String name, String... labels) {
    Matcher sample = SAMPLE.matcher(body);
    while (sample.find()) {
      if (!sample.group(1).equals(name)) {
        continue;
      }
      String raw = sample.group(3);
      boolean all = true;
      for (int i = 0; i < labels.length; i += 2) {
        boolean found = false;
        if (raw != null) {
          Matcher label = LABEL.matcher(raw);
          while (label.find()) {
            if (label.group(1).equals(labels[i]) && label.group(2).equals(labels[i + 1])) {
              found = true;
            }
          }
        }
        all &= found;
      }
      if (all) {
        return Double.valueOf(sample.group(4));
      }
    }
    return null;
  }
}
