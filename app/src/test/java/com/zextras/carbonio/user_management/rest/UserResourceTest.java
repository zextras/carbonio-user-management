// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.rest;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.MAX_BATCH_USER_IDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.user_management.auth.TokenStoreUnavailableException;
import com.zextras.carbonio.user_management.ldap.AmbiguousMatchException;
import com.zextras.carbonio.user_management.ldap.DirectoryException;
import com.zextras.carbonio.user_management.logging.LogCapture;
import com.zextras.carbonio.user_management.record.UserInfo;
import com.zextras.carbonio.user_management.record.UserMyself;
import com.zextras.carbonio.user_management.rest.dto.MyselfDto;
import com.zextras.carbonio.user_management.rest.dto.UserInfoDto;
import com.zextras.carbonio.user_management.service.UserService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jboss.resteasy.reactive.RestResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class UserResourceTest {

  private UserService userService;
  private UserResource resource;

  @BeforeEach
  void setUp() {
    userService = mock(UserService.class);
    resource = new UserResource(userService);
  }

  private UserInfo sampleUserInfo() {
    return new UserInfo(
        "user-1",
        "user@example.com",
        "John Doe",
        "example.com",
        "ACTIVE",
        "INTERNAL",
        "cos-1",
        "dom-1",
        true);
  }

  @Nested
  class GetMyselfTests {

    @Test
    void returnsOkWithMyselfDto() {
      UserMyself myself =
          new UserMyself(
              "user-1",
              "user@example.com",
              "John Doe",
              "example.com",
              "ACTIVE",
              "INTERNAL",
              "cos-1",
              "dom-1",
              true,
              "it",
              List.of("carbonioFeatureFilesEnabled"),
              Map.of("carbonioWscMaxGroupMembers", "50"));
      when(userService.getUserMyself("token-1")).thenReturn(Optional.of(myself));

      RestResponse<MyselfDto> response = resource.getMyself("token-1");

      assertThat(response.getStatus()).isEqualTo(200);
      MyselfDto dto = response.getEntity();
      assertThat(dto.info().userId()).isEqualTo("user-1");
      assertThat(dto.info().cosId()).isEqualTo("cos-1");
      assertThat(dto.info().domainId()).isEqualTo("dom-1");
      assertThat(dto.info().isGlobalAdmin()).isTrue();
      assertThat(dto.locale()).isEqualTo("it");
      assertThat(dto.features()).containsExactly("carbonioFeatureFilesEnabled");
      assertThat(dto.capabilities()).containsEntry("carbonioWscMaxGroupMembers", "50");
    }

    @Test
    void returns401WhenTokenInvalid() {
      when(userService.getUserMyself("token-1")).thenReturn(Optional.empty());

      RestResponse<MyselfDto> response = resource.getMyself("token-1");

      assertThat(response.getStatus()).isEqualTo(401);
    }

  }

  @Nested
  class GetByIdTests {

    @Test
    void returnsOkWithUserInfoDto() {
      when(userService.getUserById("user-1")).thenReturn(Optional.of(sampleUserInfo()));

      RestResponse<UserInfoDto> response = resource.getById("user-1");

      assertThat(response.getStatus()).isEqualTo(200);
      UserInfoDto dto = response.getEntity();
      assertThat(dto.userId()).isEqualTo("user-1");
      assertThat(dto.email()).isEqualTo("user@example.com");
      assertThat(dto.cosId()).isEqualTo("cos-1");
      assertThat(dto.domainId()).isEqualTo("dom-1");
      assertThat(dto.isGlobalAdmin()).isTrue();
    }

  }

  @Nested
  class GetByEmailTests {

    @Test
    void returns404WhenEmailIsInvalid() {
      when(userService.getUserByEmail(anyString())).thenThrow(new IllegalArgumentException("bad"));

      RestResponse<UserInfoDto> response = resource.getByEmail("not-an-email");

      assertThat(response.getStatus()).isEqualTo(404);
    }

  }

  @Nested
  class GetUsersTests {

    @Test
    void returnsOkWithUserList() {
      UserInfo u1 =
          new UserInfo(
              "id-1", "a@x.com", "A", "x.com", "ACTIVE", "INTERNAL", "cos-1", "dom-1", true);
      UserInfo u2 =
          new UserInfo("id-2", "b@x.com", "B", "x.com", "CLOSED", "GUEST", "cos-2", "dom-2", false);
      when(userService.getUsers(anyList())).thenReturn(List.of(u1, u2));

      RestResponse<List<UserInfoDto>> response = resource.getUsers(List.of("id-1", "id-2"));

      assertThat(response.getStatus()).isEqualTo(200);
      List<UserInfoDto> dtos = response.getEntity();
      assertThat(dtos).hasSize(2);
      assertThat(dtos.get(0).userId()).isEqualTo("id-1");
      assertThat(dtos.get(1).status()).isEqualTo("CLOSED");
    }

  }

  enum Endpoint {
    MYSELF,
    ID,
    EMAIL,
    BATCH
  }

  enum LookedUp {
    ID,
    EMAIL
  }

  static Stream<Arguments> aDependencyFailureMapsToItsStatus() {
    return Stream.of(
        Arguments.of(Endpoint.MYSELF, new DirectoryException("ldap down", null), 424),
        Arguments.of(Endpoint.ID, new DirectoryException("ldap down", null), 424),
        Arguments.of(Endpoint.EMAIL, new DirectoryException("ldap down", null), 424),
        Arguments.of(Endpoint.BATCH, new DirectoryException("ldap down", null), 424),
        Arguments.of(Endpoint.ID, new AmbiguousMatchException("two"), 500),
        Arguments.of(
            Endpoint.MYSELF,
            new TokenStoreUnavailableException("Redis token store unavailable", null),
            424));
  }

  @ParameterizedTest
  @MethodSource
  void aDependencyFailureMapsToItsStatus(Endpoint endpoint, RuntimeException failure, int status) {
    when(userService.getUserMyself(anyString())).thenThrow(failure);
    when(userService.getUserById(anyString())).thenThrow(failure);
    when(userService.getUserByEmail(anyString())).thenThrow(failure);
    when(userService.getUsers(anyList())).thenThrow(failure);
    boolean tokenStoreOutage = failure instanceof TokenStoreUnavailableException;

    try (LogCapture log = new LogCapture()) {
      for (int i = 0; i < (tokenStoreOutage ? 3 : 1); i++) {
        int actual =
            switch (endpoint) {
              case MYSELF -> resource.getMyself("tok").getStatus();
              case ID -> resource.getById("user-1").getStatus();
              case EMAIL -> resource.getByEmail("user@example.com").getStatus();
              case BATCH -> resource.getUsers(List.of("id-1")).getStatus();
            };
        assertThat(actual).isEqualTo(status);
      }
      if (tokenStoreOutage) {
        assertThat(log.lines()).noneMatch(line -> line.startsWith("ERROR"));
        assertThat(log.lines()).noneMatch(line -> line.contains("tok "));
      }
    }
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = " ")
  void aMissingEmptyOrBlankCookieIs401(String token) {
    assertThat(resource.getMyself(token).getStatus()).isEqualTo(401);
    verifyNoInteractions(userService);
  }

  @ParameterizedTest
  @EnumSource(LookedUp.class)
  void anUnknownUserIs404(LookedUp lookedUp) {
    when(userService.getUserById("missing")).thenReturn(Optional.empty());
    when(userService.getUserByEmail("nope@x.com")).thenReturn(Optional.empty());

    int status =
        lookedUp == LookedUp.ID
            ? resource.getById("missing").getStatus()
            : resource.getByEmail("nope@x.com").getStatus();

    assertThat(status).isEqualTo(404);
  }

  static Stream<Arguments> theBatchIsLimitedToMaxBatchUserIds() {
    return Stream.of(
        Arguments.of(null, 400),
        Arguments.of(ids(MAX_BATCH_USER_IDS + 1), 400),
        Arguments.of(ids(MAX_BATCH_USER_IDS), 200));
  }

  private static List<String> ids(int count) {
    return IntStream.rangeClosed(1, count).mapToObj(i -> "id-" + i).toList();
  }

  @ParameterizedTest
  @MethodSource
  void theBatchIsLimitedToMaxBatchUserIds(List<String> ids, int status) {
    when(userService.getUsers(anyList())).thenReturn(List.of());

    assertThat(resource.getUsers(ids).getStatus()).isEqualTo(status);

    if (status == 400) {
      verifyNoInteractions(userService);
    }
  }
}
