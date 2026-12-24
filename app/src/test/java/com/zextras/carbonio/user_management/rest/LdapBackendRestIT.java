// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.rest;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import com.zextras.carbonio.user_management.BaseIT;
import com.zextras.carbonio.user_management.EphemeralBackendTestResource;
import com.zextras.carbonio.user_management.MailboxStackTestResource;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusIntegrationTest;
import org.junit.jupiter.api.Test;

@QuarkusIntegrationTest
@WithTestResource(MailboxStackTestResource.class)
@WithTestResource(
    value = EphemeralBackendTestResource.LdapDefault.class,
    restrictToAnnotatedClass = true)
class LdapBackendRestIT extends BaseIT {

  @Test
  void anLdapUrlRegistersTokensInLdapAndKeepsServingALoggedOutTokenFromTheCache()
      throws Exception {
    String token = soapAuthenticate(TEST_USER_EMAIL, TEST_PASSWORD);
    given()
        .header("ZM_AUTH_TOKEN", token)
        .when()
        .get("/internal/users/myself")
        .then()
        .statusCode(200)
        .body("info.userId", equalTo(testUserId));

    soapLogout(token);

    given().header("ZM_AUTH_TOKEN", token).when().get("/internal/users/myself").then().statusCode(200);
  }
}
