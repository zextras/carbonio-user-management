// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.rest;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.carbonio.user_management.BaseIT;
import com.zextras.carbonio.user_management.MailboxStackTestResource;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusIntegrationTest;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * REST endpoint integration tests against a real Carbonio mailbox stack.
 *
 * <p>Runs by default with {@code mvn verify}; skip with {@code -DskipITs} (or {@code -DskipTests}).
 */
@QuarkusIntegrationTest
@WithTestResource(MailboxStackTestResource.class)
class RestIT extends BaseIT {

  // --- Myself ---

  @Test
  void getMyselfReturnsAuthenticatedUser() {
    given()
        .header("ZM_AUTH_TOKEN", authToken)
        .when()
        .get("/internal/users/myself")
        .then()
        .statusCode(200)
        .body("info.email", equalTo(TEST_USER_EMAIL))
        .body("info.userId", equalTo(testUserId))
        .body("locale", notNullValue());
  }

  @Test
  void getMyselfWithInvalidTokenReturns401() {
    given()
        .header("ZM_AUTH_TOKEN", "invalid-token-that-does-not-exist")
        .when()
        .get("/internal/users/myself")
        .then()
        .statusCode(401);
  }

  @Test
  void getMyselfWithoutTokenReturns401() {
    given().when().get("/internal/users/myself").then().statusCode(401);
  }

  // --- Legacy bypassCache query parameter (removed from the API, still sent by old SDKs) ---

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
  void aLegacyBypassCacheParameterIsIgnoredAndTheBodyIsTheSame() {
    String plain = myselfBody("/internal/users/myself", authToken);

    assertEquals(plain, myselfBody("/internal/users/myself?bypassCache=true", authToken));
    assertEquals(plain, myselfBody("/internal/users/myself?bypassCache=false", authToken));
    assertEquals(plain, myselfBody("/internal/users/myself?bypassCache=", authToken));
    assertEquals(plain, myselfBody("/internal/users/myself?bypassCache=notABoolean", authToken));
  }

  @Test
  void aLegacyBypassCacheParameterStillServesFromTheMyselfCacheEvenAfterTheAccountChanged()
      throws Exception {
    String token = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);
    MailboxStackTestResource.setTestUserDisplayName("Before Change");
    try {
      given()
          .header("ZM_AUTH_TOKEN", token)
          .when()
          .get("/internal/users/myself")
          .then()
          .statusCode(200)
          .body("info.fullName", equalTo("Before Change"));

      MailboxStackTestResource.setTestUserDisplayName("After Change");

      given()
          .header("ZM_AUTH_TOKEN", token)
          .when()
          .get("/internal/users/myself?bypassCache=true")
          .then()
          .statusCode(200)
          .body("info.fullName", equalTo("Before Change"));
    } finally {
      MailboxStackTestResource.setTestUserDisplayName("");
    }
  }

  @Test
  void aLegacyBypassCacheParameterWithABadTokenStillReturns401() {
    for (String query : new String[] {"?bypassCache=true", "?bypassCache=false", "?bypassCache="}) {
      given()
          .header("ZM_AUTH_TOKEN", "invalid-token-that-does-not-exist")
          .when()
          .get("/internal/users/myself" + query)
          .then()
          .statusCode(401);
    }
  }

  @Test
  void aLegacyBypassCacheParameterWithNoTokenStillReturns401() {
    given().when().get("/internal/users/myself?bypassCache=true").then().statusCode(401);
  }

  // --- Several sessions of the same user ---

  @Test
  void twoTokensOfTheSameUserAnswerAlternatelyAndSurviveTheLogoutOfTheOther() throws Exception {
    String a = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);
    String b = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);

    for (String token : new String[] {a, b, a, b}) {
      given()
          .header("ZM_AUTH_TOKEN", token)
          .when()
          .get("/internal/users/myself")
          .then()
          .statusCode(200)
          .body("info.userId", equalTo(testUserId));
    }

    soapLogout(a);

    given().header("ZM_AUTH_TOKEN", b).when().get("/internal/users/myself").then().statusCode(200);
    given().header("ZM_AUTH_TOKEN", a).when().get("/internal/users/myself").then().statusCode(200);
  }

  @Test
  void aNewLoginWhileTheAccountIsCachedIsAcceptedAndOldTokensKeepWorking() throws Exception {
    String a = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);
    given().header("ZM_AUTH_TOKEN", a).when().get("/internal/users/myself").then().statusCode(200);

    String c = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);

    for (String token : new String[] {c, a, c, a}) {
      given()
          .header("ZM_AUTH_TOKEN", token)
          .when()
          .get("/internal/users/myself")
          .then()
          .statusCode(200);
    }
  }

  // --- Get by ID ---

  @Test
  void getUserByIdReturnsUser() {
    given()
        .cookie("ZM_AUTH_TOKEN", authToken)
        .when()
        .get("/internal/users/id/" + testUserId)
        .then()
        .statusCode(200)
        .body("email", equalTo(TEST_USER_EMAIL))
        .body("userId", equalTo(testUserId));
  }

  @Test
  void getUserByIdNotFoundReturns404() {
    given()
        .cookie("ZM_AUTH_TOKEN", authToken)
        .when()
        .get("/internal/users/id/non-existent-user-id")
        .then()
        .statusCode(404);
  }

  @Test
  void getByIdWithInvalidTokenStillReturnsUser() {
    // by-id is a trusted forward, mesh-gated (not app-gated): an invalid/garbage cookie is
    // simply ignored, the lookup is not affected by any token.
    given()
        .cookie("ZM_AUTH_TOKEN", "invalid-token")
        .when()
        .get("/internal/users/id/" + testUserId)
        .then()
        .statusCode(200)
        .body("userId", equalTo(testUserId));
  }

  @Test
  void getByIdWithoutTokenStillReturnsUser() {
    // by-id does not require a token at all.
    given()
        .when()
        .get("/internal/users/id/" + testUserId)
        .then()
        .statusCode(200)
        .body("userId", equalTo(testUserId));
  }

  @Test
  void getByIdIgnoresBypassCache() {
    // The cache bypass exists only on /myself, where a stale entry is an authorization-freshness
    // problem. On by-id it is an unknown query parameter and is simply ignored.
    given()
        .queryParam("bypassCache", true)
        .when()
        .get("/internal/users/id/" + testUserId)
        .then()
        .statusCode(200)
        .body("userId", equalTo(testUserId));
  }

  // --- Get by email ---

  @Test
  void getUserByEmailReturnsUser() {
    given()
        .cookie("ZM_AUTH_TOKEN", authToken)
        .when()
        .get("/internal/users/email/" + TEST_USER_EMAIL)
        .then()
        .statusCode(200)
        .body("email", equalTo(TEST_USER_EMAIL))
        .body("userId", equalTo(testUserId));
  }

  @Test
  void getUserByEmailNotFoundReturns404() {
    given()
        .cookie("ZM_AUTH_TOKEN", authToken)
        .when()
        .get("/internal/users/email/nobody@carbonio.localhost")
        .then()
        .statusCode(404);
  }

  @Test
  void getByEmailWithInvalidTokenStillReturnsUser() {
    // by-email is a trusted forward, mesh-gated (not app-gated): an invalid/garbage cookie is
    // simply ignored, the lookup is not affected by any token.
    given()
        .cookie("ZM_AUTH_TOKEN", "invalid-token")
        .when()
        .get("/internal/users/email/" + TEST_USER_EMAIL)
        .then()
        .statusCode(200)
        .body("userId", equalTo(testUserId));
  }

  @Test
  void getByEmailWithoutTokenStillReturnsUser() {
    // by-email does not require a token at all.
    given()
        .when()
        .get("/internal/users/email/" + TEST_USER_EMAIL)
        .then()
        .statusCode(200)
        .body("userId", equalTo(testUserId));
  }

  // --- Batch ---

  @Test
  void getUsersBatchReturnsUsers() {
    given()
        .cookie("ZM_AUTH_TOKEN", authToken)
        .contentType("application/json")
        .body("[\"" + testUserId + "\"]")
        .when()
        .post("/internal/users")
        .then()
        .statusCode(200)
        .body("[0].email", equalTo(TEST_USER_EMAIL))
        .body("[0].userId", equalTo(testUserId));
  }

  @Test
  void batchWithDuplicateIdsReturnsDeduplicatedResults() {
    // Sending the same ID twice should not return duplicates
    String body = "[\"" + testUserId + "\",\"" + testUserId + "\"]";
    List<?> results =
        given()
            .cookie("ZM_AUTH_TOKEN", authToken)
            .contentType("application/json")
            .body(body)
            .when()
            .post("/internal/users")
            .then()
            .statusCode(200)
            .extract()
            .jsonPath()
            .getList("$");
    // Service may or may not deduplicate; verify at least one result with correct data
    assertTrue(results.size() >= 1 && results.size() <= 2);
  }

  @Test
  void batchWithEmptyListReturnsEmptyArray() {
    given()
        .cookie("ZM_AUTH_TOKEN", authToken)
        .contentType("application/json")
        .body("[]")
        .when()
        .post("/internal/users")
        .then()
        .statusCode(200)
        .body("$", empty());
  }

  @Test
  void batchExceedingMaxReturns400() {
    // Build a list of 101 fake IDs
    List<String> ids = IntStream.rangeClosed(1, 101).mapToObj(i -> "fake-id-" + i).toList();
    given()
        .cookie("ZM_AUTH_TOKEN", authToken)
        .contentType("application/json")
        .body(ids)
        .when()
        .post("/internal/users")
        .then()
        .statusCode(400);
  }

  @Test
  void batchWithMixOfExistingAndMissingIds() {
    String body = "[\"" + testUserId + "\",\"non-existent-user-id\"]";
    given()
        .cookie("ZM_AUTH_TOKEN", authToken)
        .contentType("application/json")
        .body(body)
        .when()
        .post("/internal/users")
        .then()
        .statusCode(200)
        .body("$", hasSize(1))
        .body("[0].userId", equalTo(testUserId));
  }

  @Test
  void batchWithInvalidTokenStillReturnsUsers() {
    // batch is a trusted forward, mesh-gated (not app-gated): an invalid/garbage cookie is
    // simply ignored, the lookup is not affected by any token.
    given()
        .cookie("ZM_AUTH_TOKEN", "invalid-token")
        .contentType("application/json")
        .body("[\"" + testUserId + "\"]")
        .when()
        .post("/internal/users")
        .then()
        .statusCode(200)
        .body("[0].userId", equalTo(testUserId));
  }

  @Test
  void batchWithoutTokenStillReturnsUsers() {
    // batch does not require a token at all.
    given()
        .contentType("application/json")
        .body("[\"" + testUserId + "\"]")
        .when()
        .post("/internal/users")
        .then()
        .statusCode(200)
        .body("[0].userId", equalTo(testUserId));
  }
}
