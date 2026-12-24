// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.rest;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import com.zextras.carbonio.user_management.BaseIT;
import com.zextras.carbonio.user_management.EphemeralBackendTestResource;
import com.zextras.carbonio.user_management.MailboxStackTestResource;
import com.zextras.carbonio.user_management.testsupport.RedisTestServer;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;

@QuarkusIntegrationTest
@WithTestResource(MailboxStackTestResource.class)
@WithTestResource(EphemeralBackendTestResource.Redis.class)
class RedisRestIT extends BaseIT {

  @AfterEach
  void restoreRedis() {
    RedisTestServer.unpause();
  }

  private static String key(String token) {
    String data = token.substring(token.indexOf('_', token.indexOf('_') + 1) + 1);
    String decoded = new String(HexFormat.of().parseHex(data), StandardCharsets.UTF_8);
    Matcher matcher = Pattern.compile("tid=\\d+:(\\d+);").matcher(decoded);
    if (!matcher.find()) {
      throw new IllegalStateException("No tid in the auth token");
    }
    return "ACCOUNT|" + testUserId + "|zimbraAuthTokens|" + matcher.group(1);
  }

  private static void register(String token) {
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.psetex(key(token), 600_000, "test");
    }
  }

  private static void unregister(String token) {
    try (Jedis jedis = RedisTestServer.connect()) {
      jedis.del(key(token));
    }
  }

  private static int myselfStatus(String token) {
    return given()
        .header("ZM_AUTH_TOKEN", token)
        .when()
        .get("/internal/users/myself")
        .then()
        .extract()
        .statusCode();
  }

  @Test
  void aTokenRegisteredOnlyInRedisIsAcceptedAndAnLdapOnlyOneIsNot() throws Exception {
    String token = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);

    given()
        .header("ZM_AUTH_TOKEN", token)
        .when()
        .get("/internal/users/myself")
        .then()
        .statusCode(401);

    register(token);

    given()
        .header("ZM_AUTH_TOKEN", token)
        .when()
        .get("/internal/users/myself")
        .then()
        .statusCode(200)
        .body("info.userId", equalTo(testUserId));
  }

  @Test
  void aTokenWhoseKeyIsDeletedGets401AtOnceDespiteTheCachedResult() throws Exception {
    String token = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);
    register(token);
    for (int i = 0; i < 3; i++) {
      given()
          .header("ZM_AUTH_TOKEN", token)
          .when()
          .get("/internal/users/myself")
          .then()
          .statusCode(200);
    }

    unregister(token);

    given()
        .header("ZM_AUTH_TOKEN", token)
        .when()
        .get("/internal/users/myself")
        .then()
        .statusCode(401);
  }

  @Test
  void aStoppedRedisAnswers424OnMyselfOnlyAndTheServiceRecovers() throws Exception {
    String token = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);
    register(token);
    given()
        .header("ZM_AUTH_TOKEN", token)
        .when()
        .get("/internal/users/myself")
        .then()
        .statusCode(200);

    RedisTestServer.pause();

    org.junit.jupiter.api.Assertions.assertEquals(424, myselfStatus(token));
    given()
        .when()
        .get("/internal/users/id/" + testUserId)
        .then()
        .statusCode(200)
        .body("userId", equalTo(testUserId));

    RedisTestServer.unpause();

    org.junit.jupiter.api.Assertions.assertEquals(200, myselfStatus(token));
  }
}
