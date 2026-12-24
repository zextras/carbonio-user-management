// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.github.benmanes.caffeine.cache.Ticker;
import com.zextras.carbonio.user_management.auth.TokenStoreUnavailableException;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import com.zextras.carbonio.user_management.cache.UserInfoCache;
import com.zextras.carbonio.user_management.cache.UserMyselfCache;
import com.zextras.carbonio.user_management.ldap.DirectoryException;
import com.zextras.carbonio.user_management.ldap.LdapSettings;
import com.zextras.carbonio.user_management.record.UserInfo;
import com.zextras.carbonio.user_management.record.UserMyself;
import com.zextras.carbonio.user_management.service.UserDirectory.AuthenticatedUser;
import com.zextras.carbonio.user_management.service.UserDirectory.UserEntry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class UserServiceTest {

  private UserDirectory directory;
  private UserInfoCache userInfoCache;
  private UserMyselfCache userMyselfCache;
  private UserService userService;

  @BeforeEach
  void setUp() {
    directory = mock(UserDirectory.class);
    userInfoCache = mock(UserInfoCache.class);
    userMyselfCache = mock(UserMyselfCache.class);
    when(userInfoCache.isCacheEnabled()).thenReturn(true);
    when(userMyselfCache.isCacheEnabled()).thenReturn(true);
    when(directory.normalizeEmail(any())).thenAnswer(i -> i.getArgument(0));
    userService =
        new UserService(directory, userInfoCache, userMyselfCache, LdapSettings.defaults());
  }

  private static UserEntry entry(UserInfo info) {
    return new UserEntry(info, List.of(), Duration.ofMinutes(15));
  }

  private static List<UserEntry> entries(UserInfo... infos) {
    return java.util.Arrays.stream(infos).map(UserServiceTest::entry).toList();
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
        false);
  }

  private UserMyself sampleMyself() {
    return new UserMyself(
        "user-1",
        "user@example.com",
        "John Doe",
        "example.com",
        "ACTIVE",
        "INTERNAL",
        "cos-1",
        "dom-1",
        false,
        "en",
        List.of("carbonioFeatureFilesEnabled"),
        Map.of());
  }

  private long futureExpiresAt() {
    return System.currentTimeMillis() + 3_600_000L;
  }

  private AuthenticatedUser sampleAuthenticated() {
    return new AuthenticatedUser(sampleMyself(), 3_600_000L, entry(sampleUserInfo()));
  }

  enum Lookup {
    MYSELF,
    ID
  }

  enum Operation {
    MYSELF,
    ID,
    EMAIL,
    BATCH
  }

  @Nested
  class DisabledCacheTests {

    @ParameterizedTest
    @EnumSource(Lookup.class)
    void aDisabledCacheStoresNothing(Lookup lookup) throws Exception {
      when(userMyselfCache.isCacheEnabled()).thenReturn(false);
      when(userInfoCache.isCacheEnabled()).thenReturn(false);
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(directory.byToken("token-1")).thenReturn(Optional.of(sampleAuthenticated()));
      when(directory.byId("user-1")).thenReturn(Optional.of(entry(sampleUserInfo())));
      when(userMyselfCache.computeExpiresAt(anyLong())).thenReturn(futureExpiresAt());

      if (lookup == Lookup.MYSELF) {
        assertThat(userService.getUserMyself("token-1")).contains(sampleMyself());
      } else {
        assertThat(userService.getUserById("user-1")).contains(sampleUserInfo());
      }

      verify(userMyselfCache, never()).put(any(), any(), any(), anyLong(), anyBoolean());
      verify(userInfoCache, never()).put(any(), any(), any());
    }
  }

  @Nested
  class GetUserMyselfTests {

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void returnsCachedResultWhenCacheHit(boolean userInfoAlreadyCached) {
      UserMyself myself = sampleMyself();
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.of(myself));
      when(userInfoCache.getByUserId("user-1"))
          .thenReturn(userInfoAlreadyCached ? Optional.of(sampleUserInfo()) : Optional.empty());

      Optional<UserMyself> result = userService.getUserMyself("token-1");

      assertThat(result).contains(myself);
      verifyNoInteractions(directory);
      verify(userInfoCache, never()).put(any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({"3600000, 10, 10000", "5000, 600, 5000", "3600000, 0, 0"})
    void theMyselfTtlIsTheSmallestOfTheSessionAndTheAccountRemainingTtl(
        long sessionLifetimeMs, long accountTtlSeconds, long expectedTtlMs) {
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
      when(directory.byToken("token-1"))
          .thenReturn(
              Optional.of(
                  new AuthenticatedUser(
                      sampleMyself(),
                      sessionLifetimeMs,
                      new UserEntry(
                          sampleUserInfo(), List.of(), Duration.ofSeconds(accountTtlSeconds)))));
      when(userMyselfCache.computeExpiresAt(anyLong())).thenReturn(futureExpiresAt());

      assertThat(userService.getUserMyself("token-1")).contains(sampleMyself());

      if (expectedTtlMs == 0) {
        verify(userMyselfCache, never()).put(any(), any(), any(), anyLong());
      } else {
        verify(userMyselfCache).computeExpiresAt(expectedTtlMs);
      }
    }

    @Test
    void directoryLoad_warmsUserInfoWithAliasesForTheRemainingTtlOfTheAccount() {
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
      UserEntry source =
          new UserEntry(
              sampleUserInfo(),
              List.of("alias@example.com", "old@example.com"),
              Duration.ofSeconds(42));
      when(directory.byToken("token-1"))
          .thenReturn(Optional.of(new AuthenticatedUser(sampleMyself(), 3_600_000L, source)));
      when(userMyselfCache.computeExpiresAt(anyLong())).thenReturn(futureExpiresAt());

      userService.getUserMyself("token-1");

      verify(userInfoCache)
          .put(
              sampleUserInfo(),
              List.of("alias@example.com", "old@example.com"),
              Duration.ofSeconds(42));
    }

    private AuthenticatedUser authenticated(long sessionLifetimeMs, Duration accountTtl) {
      return new AuthenticatedUser(
          sampleMyself(),
          sessionLifetimeMs,
          new UserEntry(sampleUserInfo(), List.of(), accountTtl));
    }

  }

  @Nested
  class GetUserMyselfWithRealCacheTests {

    private UserService serviceWithRealCache() {
      Ticker ticker = Ticker.systemTicker();
      UserMyselfCache realCache =
          new UserMyselfCache(TestCacheSettings.of(900, ticker), ticker, Clock.systemUTC());
      return new UserService(directory, userInfoCache, realCache, LdapSettings.defaults());
    }

    @Test
    void secondCallIsServedFromTheCacheWithoutTouchingTheDirectory() throws Exception {
      UserService service = serviceWithRealCache();
      when(directory.byToken("token-1")).thenReturn(Optional.of(sampleAuthenticated()));
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.of(sampleUserInfo()));

      service.getUserMyself("token-1");
      service.getUserMyself("token-1");
      service.getUserMyself("token-1");

      verify(directory, times(1)).byToken("token-1");
    }

    @Test
    void aRejectedTokenIsNotCachedAndAsksTheDirectoryAgain() throws Exception {
      UserService service = serviceWithRealCache();
      when(directory.byToken("token-1")).thenReturn(Optional.empty());

      assertThat(service.getUserMyself("token-1")).isEmpty();
      assertThat(service.getUserMyself("token-1")).isEmpty();

      verify(directory, times(2)).byToken("token-1");
    }
  }

  @Nested
  class GetUserByIdTests {

    @Test
    void returnsCachedResultWhenCacheHit() {
      UserInfo userInfo = sampleUserInfo();
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.of(userInfo));

      Optional<UserInfo> result = userService.getUserById("user-1");

      assertThat(result).contains(userInfo);
      verifyNoInteractions(directory);
    }

    @Test
    void directorySuccess_cachesAndReturnsUserInfo() throws Exception {
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(directory.byId("user-1")).thenReturn(Optional.of(entry(sampleUserInfo())));

      Optional<UserInfo> result = userService.getUserById("user-1");

      assertThat(result).isPresent();
      assertThat(result.get().userId()).isEqualTo("user-1");
      assertThat(result.get().cosId()).isEqualTo("cos-1");
      assertThat(result.get().domainId()).isEqualTo("dom-1");
      verify(userInfoCache).put(any(UserInfo.class), any(), any());
    }

  }

  @Nested
  class DirectoryFailureTests {

    @ParameterizedTest
    @EnumSource(Operation.class)
    void aDirectoryFailurePropagatesAndCachesNothing(Operation operation) {
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(userInfoCache.getByEmail("user@example.com")).thenReturn(Optional.empty());
      DirectoryException failure = new DirectoryException("ldap down", null);
      when(directory.byToken("token-1")).thenThrow(failure);
      when(directory.byId("user-1")).thenThrow(failure);
      when(directory.byEmail("user@example.com")).thenThrow(failure);
      when(directory.byIds(any())).thenThrow(failure);

      assertThatThrownBy(
              () -> {
                switch (operation) {
                  case MYSELF -> userService.getUserMyself("token-1");
                  case ID -> userService.getUserById("user-1");
                  case EMAIL -> userService.getUserByEmail("user@example.com");
                  case BATCH -> userService.getUsers(List.of("user-1"));
                }
              })
          .isSameAs(failure);

      verify(userMyselfCache, never()).put(any(), any(), any(), anyLong());
      verify(userMyselfCache, never()).put(any(), any(), any(), anyLong(), anyBoolean());
      verify(userInfoCache, never()).put(any(), any(), any());
    }
  }

  @Nested
  class DirectoryMissTests {

    @ParameterizedTest
    @EnumSource(
        value = Operation.class,
        names = {"ID", "EMAIL"})
    void aDirectoryMissAnswersEmptyAndCachesNothing(Operation operation) {
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(userInfoCache.getByEmail("user@example.com")).thenReturn(Optional.empty());
      when(directory.byId("user-1")).thenReturn(Optional.empty());
      when(directory.byEmail("user@example.com")).thenReturn(Optional.empty());

      Optional<UserInfo> result =
          operation == Operation.ID
              ? userService.getUserById("user-1")
              : userService.getUserByEmail("user@example.com");

      assertThat(result).isEmpty();
      verify(userInfoCache, never()).put(any(), any(), any());
    }
  }

  @Nested
  class EmailIndexWithRealCacheTests {

    private UserService serviceWithRealInfoCache() {
      Ticker ticker = Ticker.systemTicker();
      UserInfoCache realCache = new UserInfoCache(TestCacheSettings.of(900, ticker), ticker);
      return new UserService(directory, realCache, userMyselfCache, LdapSettings.defaults());
    }

    @Test
    void looksUpTheCacheWithTheNormalizedAddress() {
      when(directory.normalizeEmail("User@Example.com")).thenReturn("user@example.com");
      when(userInfoCache.getByEmail("user@example.com")).thenReturn(Optional.of(sampleUserInfo()));

      Optional<UserInfo> result = userService.getUserByEmail("User@Example.com");

      assertThat(result).contains(sampleUserInfo());
      verify(directory, never()).byEmail(any());
    }

    @Test
    void anAliasLoadedOnceServesEveryAddressOfTheAccountFromTheCache() {
      UserService service = serviceWithRealInfoCache();
      when(directory.normalizeEmail(any())).thenAnswer(i -> i.<String>getArgument(0).toLowerCase());
      when(directory.byEmail("alias@example.com"))
          .thenReturn(
              Optional.of(
                  new UserEntry(
                      sampleUserInfo(),
                      List.of("alias@example.com", "old@example.com"),
                      Duration.ofMinutes(15))));

      assertThat(service.getUserByEmail("ALIAS@example.com")).contains(sampleUserInfo());
      assertThat(service.getUserByEmail("old@Example.com")).contains(sampleUserInfo());
      assertThat(service.getUserByEmail("user@example.com")).contains(sampleUserInfo());
      assertThat(service.getUserById("user-1")).contains(sampleUserInfo());

      verify(directory, times(1)).byEmail(any());
      verify(directory, never()).byId(any());
    }
  }

  @Nested
  class GetUsersTests {

    @Test
    void allCacheHitsSkipsDirectory() {
      UserInfo u1 = sampleUserInfo();
      UserInfo u2 =
          new UserInfo(
              "user-2",
              "u2@example.com",
              "Jane",
              "example.com",
              "ACTIVE",
              "INTERNAL",
              "cos-2",
              "dom-2",
              false);
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.of(u1));
      when(userInfoCache.getByUserId("user-2")).thenReturn(Optional.of(u2));

      List<UserInfo> result = userService.getUsers(List.of("user-1", "user-2"));

      assertThat(result).containsExactly(u1, u2);
      verifyNoInteractions(directory);
    }

    @Test
    void deduplicatesUserIds() throws Exception {
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(directory.byIds(List.of("user-1"))).thenReturn(entries(sampleUserInfo()));

      List<UserInfo> result = userService.getUsers(List.of("user-1", "user-1"));

      assertThat(result).hasSize(1);
    }

    @Test
    void keepsRequestOrderAcrossCacheHitsAndDirectoryResults() {
      UserInfo u1 = sampleUserInfo();
      UserInfo u2 =
          new UserInfo(
              "user-2",
              "u2@example.com",
              "Jane",
              "example.com",
              "ACTIVE",
              "INTERNAL",
              "cos-2",
              "dom-2",
              false);
      UserInfo u3 =
          new UserInfo(
              "user-3",
              "u3@example.com",
              "Jim",
              "example.com",
              "ACTIVE",
              "INTERNAL",
              "cos-3",
              "dom-3",
              false);
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(userInfoCache.getByUserId("user-2")).thenReturn(Optional.of(u2));
      when(userInfoCache.getByUserId("user-3")).thenReturn(Optional.empty());
      when(userInfoCache.getByUserId("user-missing")).thenReturn(Optional.empty());
      when(directory.byIds(List.of("user-1", "user-3", "user-missing")))
          .thenReturn(entries(u3, u1));

      List<UserInfo> result =
          userService.getUsers(List.of("user-1", "user-2", "user-3", "user-missing"));

      assertThat(result).containsExactly(u1, u2, u3);
    }

    @Test
    void emptyInputReturnsEmpty() {
      List<UserInfo> result = userService.getUsers(List.of());
      assertThat(result).isEmpty();
      verifyNoInteractions(directory);
    }
  }

  @Nested
  class RevocationTests {

    private UserMyself myself() {
      return sampleMyself();
    }

    @Test
    void aRevokedCachedResultIsDroppedAndAnswersEmptyWithoutAskingTheDirectory() {
      UserService service =
          new UserService(
              directory,
              userInfoCache,
              userMyselfCache,
              LdapSettings.defaults(),
              (token, calendarResource) -> true);
      when(userMyselfCache.getByToken("t")).thenReturn(Optional.of(myself()));

      assertThat(service.getUserMyself("t")).isEmpty();

      verify(userMyselfCache).invalidateByToken("t");
      verifyNoInteractions(directory);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aResultCachedByAConcurrentLeaderIsRevalidatedBeforeItIsServed(boolean revoked) {
      UserService service =
          new UserService(
              directory,
              userInfoCache,
              userMyselfCache,
              LdapSettings.defaults(),
              (token, calendarResource) -> revoked);
      when(userMyselfCache.getByToken("t")).thenReturn(Optional.empty(), Optional.of(myself()));

      Optional<UserMyself> result = service.getUserMyself("t");

      if (revoked) {
        assertThat(result).isEmpty();
        verify(userMyselfCache).invalidateByToken("t");
      } else {
        assertThat(result).contains(myself());
        verify(userMyselfCache, never()).invalidateByToken("t");
        verifyNoInteractions(directory);
      }
    }

    @Test
    void theRevocationCheckReceivesTheCalendarResourceFlagOfTheCachedEntry() {
      boolean[] seen = {false};
      UserService service =
          new UserService(
              directory,
              userInfoCache,
              userMyselfCache,
              LdapSettings.defaults(),
              (token, calendarResource) -> {
                seen[0] = calendarResource;
                return false;
              });
      when(userMyselfCache.getByToken("t")).thenReturn(Optional.of(myself()));
      when(userMyselfCache.isCalendarResource("t")).thenReturn(true);

      service.getUserMyself("t");

      assertThat(seen[0]).isTrue();
    }

    @Test
    void anOutageOfTheRevocationCheckPropagates() {
      UserService service =
          new UserService(
              directory,
              userInfoCache,
              userMyselfCache,
              LdapSettings.defaults(),
              (token, calendarResource) -> {
                throw new TokenStoreUnavailableException("down", null);
              });
      when(userMyselfCache.getByToken("t")).thenReturn(Optional.of(myself()));

      assertThatThrownBy(() -> service.getUserMyself("t"))
          .isInstanceOf(TokenStoreUnavailableException.class);
    }
  }
}
