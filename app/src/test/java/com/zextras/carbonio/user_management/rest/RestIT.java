// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.rest;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.carbonio.user_management.BaseIT;
import com.zextras.carbonio.user_management.MailboxStackTestResource;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusIntegrationTest;
import org.junit.jupiter.api.Test;

/**
 * REST endpoint integration tests against a real Carbonio mailbox stack, with the token store on
 * LDAP (no {@code zimbraEphemeralBackendURL}).
 *
 * <p>Runs by default with {@code mvn verify}; skip with {@code -DskipITs} (or {@code -DskipTests}).
 */
@QuarkusIntegrationTest
@WithTestResource(MailboxStackTestResource.class)
class RestIT extends BaseIT {

  private static int myselfStatus(String token) {
    return given()
        .header("ZM_AUTH_TOKEN", token)
        .when()
        .get("/internal/users/myself")
        .then()
        .extract()
        .statusCode();
  }

  private static String myselfBody(String path, String token) {
    return given()
        .header("ZM_AUTH_TOKEN", token)
        .when()
        .get(path)
        .then()
        .statusCode(200)
        .extract()
        .asString();
  }

  @Test
  void aMailboxTokenGetsItsMyselfInLdapModeAndLegacyQueryParametersAreIgnored() {
    given()
        .header("ZM_AUTH_TOKEN", authToken)
        .when()
        .get("/internal/users/myself")
        .then()
        .statusCode(200)
        .body("info.email", equalTo(TEST_USER_EMAIL))
        .body("info.userId", equalTo(testUserId))
        .body("locale", notNullValue());

    String plain = myselfBody("/internal/users/myself", authToken);

    assertEquals(plain, myselfBody("/internal/users/myself?bypassCache=true", authToken));
    assertEquals(plain, myselfBody("/internal/users/myself?bypassCache=notABoolean", authToken));
  }

  @Test
  void mailboxSessionsInLdapMode() throws Exception {
    String a = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);
    assertEquals(200, myselfStatus(a));

    String b = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);
    assertEquals(200, myselfStatus(b));

    String c = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);
    soapLogout(c);
    assertEquals(401, myselfStatus(c));

    assertEquals(200, myselfStatus(a));
    assertEquals(200, myselfStatus(b));
  }

  @Test
  void lookupsByIdEmailAndBatchNeedNoToken() {
    given()
        .when()
        .get("/internal/users/id/" + testUserId)
        .then()
        .statusCode(200)
        .body("email", equalTo(TEST_USER_EMAIL))
        .body("userId", equalTo(testUserId));

    given()
        .when()
        .get("/internal/users/email/" + TEST_USER_EMAIL)
        .then()
        .statusCode(200)
        .body("userId", equalTo(testUserId));

    given()
        .contentType("application/json")
        .body("[\"" + testUserId + "\",\"non-existent-user-id\"]")
        .when()
        .post("/internal/users")
        .then()
        .statusCode(200)
        .body("$", hasSize(1))
        .body("[0].userId", equalTo(testUserId));
  }
}
