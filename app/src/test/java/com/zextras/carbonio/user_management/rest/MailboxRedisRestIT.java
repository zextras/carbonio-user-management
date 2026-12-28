// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.rest;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.zextras.carbonio.user_management.BaseIT;
import com.zextras.carbonio.user_management.EphemeralBackendTestResource;
import com.zextras.carbonio.user_management.MailboxRedisStack;
import com.zextras.carbonio.user_management.MailboxStackTestResource;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusIntegrationTest;
import java.util.Set;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;

@QuarkusIntegrationTest
@WithTestResource(MailboxStackTestResource.class)
@WithTestResource(EphemeralBackendTestResource.MailboxRedis.class)
class MailboxRedisRestIT extends BaseIT {

  private static final String RESOURCE_EMAIL = "room-1@carbonio.localhost";

  private static Set<String> keys(String prefix, String accountId) {
    try (Jedis jedis = MailboxRedisStack.connect()) {
      return jedis.keys(prefix + "|" + accountId + "|zimbraAuthTokens|*");
    }
  }

  private static int myself(String token) {
    return given()
        .header("ZM_AUTH_TOKEN", token)
        .when()
        .get("/internal/users/myself")
        .then()
        .extract()
        .statusCode();
  }

  @Test
  void aTokenWrittenByTheMailboxIsAcceptedAndRefusedAfterTheLogout() throws Exception {
    String token = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);

    assertThat(keys("ACCOUNT", testUserId)).isNotEmpty();
    given()
        .header("ZM_AUTH_TOKEN", token)
        .when()
        .get("/internal/users/myself")
        .then()
        .statusCode(200)
        .body("info.userId", equalTo(testUserId));
    assertThat(myself(token)).isEqualTo(200);

    Set<String> before = keys("ACCOUNT", testUserId);
    soapLogout(token);

    assertThat(keys("ACCOUNT", testUserId)).hasSize(before.size() - 1);
    assertThat(myself(token)).isEqualTo(401);
  }

  @Test
  void aCalendarResourceTokenWrittenByTheMailboxIsAcceptedAndRefusedAfterTheLogout()
      throws Exception {
    MailboxStackTestResource.mailboxExec(
        "out=$(zmprov ccr "
            + RESOURCE_EMAIL
            + " test-password zimbraCalResType Location displayName Room1 2>&1) || echo \"$out\" |"
            + " grep -q 'already exists'");
    String resourceId =
        MailboxStackTestResource.mailboxExec(
                "zmprov ga " + RESOURCE_EMAIL + " zimbraId | grep zimbraId: | awk '{print $2}'")
            .trim();
    assertThat(resourceId).isNotEmpty();
    String token = soapAuthenticate(RESOURCE_EMAIL, "test-password");

    assertThat(keys("CALRESOURCE", resourceId)).isNotEmpty();
    assertThat(keys("ACCOUNT", resourceId)).isEmpty();
    assertThat(myself(token)).isEqualTo(200);
    assertThat(myself(token)).isEqualTo(200);

    soapLogout(token);

    assertThat(keys("CALRESOURCE", resourceId)).isEmpty();
    assertThat(myself(token)).isEqualTo(401);
  }
}
