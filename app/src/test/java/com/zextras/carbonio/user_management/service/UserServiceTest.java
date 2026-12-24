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

    @Test
    void returnsCachedResultWhenCacheHit() {
      UserMyself myself = sampleMyself();
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.of(myself));
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.of(sampleUserInfo()));

      Optional<UserMyself> result = userService.getUserMyself("token-1");

      assertThat(result).contains(myself);
      verifyNoInteractions(directory);
    }

    @Test
    void cacheMiss_callsDirectory() throws Exception {
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
      when(directory.byToken("token-1")).thenReturn(Optional.empty());

      Optional<UserMyself> result = userService.getUserMyself("token-1");

      assertThat(result).isEmpty();
      verify(directory).byToken("token-1");
    }

    @Test
    void cacheHit_doesNotRebuildUserInfoFromTheOlderMyselfEntry() {
      UserMyself myself = sampleMyself();
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.of(myself));
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());

      userService.getUserMyself("token-1");

      verifyNoInteractions(directory);
      verify(userInfoCache, never()).put(any(), any(), any());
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

    @Test
    void theMyselfEntryNeverOutlivesTheAccountEntryItWasBuiltFrom() {
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
      when(directory.byToken("token-1"))
          .thenReturn(Optional.of(authenticated(3_600_000L, Duration.ofSeconds(10))));
      when(userMyselfCache.computeExpiresAt(anyLong())).thenReturn(futureExpiresAt());

      userService.getUserMyself("token-1");

      verify(userMyselfCache).computeExpiresAt(10_000L);
    }

    @Test
    void theMyselfEntryNeverOutlivesTheSessionEither() {
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
      when(directory.byToken("token-1"))
          .thenReturn(Optional.of(authenticated(5_000L, Duration.ofSeconds(600))));
      when(userMyselfCache.computeExpiresAt(anyLong())).thenReturn(futureExpiresAt());

      userService.getUserMyself("token-1");

      verify(userMyselfCache).computeExpiresAt(5_000L);
    }

    @Test
    void anAccountEntryWithNothingLeftMakesTheMyselfUncacheable() {
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
      when(directory.byToken("token-1"))
          .thenReturn(Optional.of(authenticated(3_600_000L, Duration.ZERO)));

      assertThat(userService.getUserMyself("token-1")).contains(sampleMyself());

      verify(userMyselfCache, never()).put(any(), any(), any(), anyLong());
    }

    @Test
    void cacheHit_skipsWarmingWhenUserInfoAlreadyCached() {
      UserMyself myself = sampleMyself();
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.of(myself));
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.of(sampleUserInfo()));

      userService.getUserMyself("token-1");

      verify(userInfoCache, never()).put(any(), any(), any());
    }

    @Test
    void directorySuccess_cachesResultAndReturnsMyself() throws Exception {
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());

      when(directory.byToken("token-1")).thenReturn(Optional.of(sampleAuthenticated()));
      when(userMyselfCache.computeExpiresAt(anyLong())).thenReturn(futureExpiresAt());
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());

      Optional<UserMyself> result = userService.getUserMyself("token-1");

      assertThat(result).isPresent();
      assertThat(result.get().userId()).isEqualTo("user-1");
      assertThat(result.get().cosId()).isEqualTo("cos-1");
      assertThat(result.get().domainId()).isEqualTo("dom-1");
      assertThat(result.get().isGlobalAdmin()).isFalse();
      verify(userMyselfCache).put(eq("token-1"), eq("user-1"), any(), anyLong(), eq(false));
    }

    @Test
    void directoryMiss_returnsEmpty() throws Exception {
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
      when(directory.byToken("token-1")).thenReturn(Optional.empty());

      Optional<UserMyself> result = userService.getUserMyself("token-1");

      assertThat(result).isEmpty();
      verify(userMyselfCache, never()).put(any(), any(), any(), anyLong());
    }

    @Test
    void cacheDisabled_directoryResultNotCached() throws Exception {
      when(userMyselfCache.isCacheEnabled()).thenReturn(false);
      when(userInfoCache.isCacheEnabled()).thenReturn(false);
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
      when(directory.byToken("token-1")).thenReturn(Optional.empty());

      Optional<UserMyself> result = userService.getUserMyself("token-1");

      assertThat(result).isEmpty();
      verify(userMyselfCache, never()).put(any(), any(), any(), anyLong());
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
    void cacheMiss_callsDirectory() throws Exception {
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(directory.byId("user-1")).thenReturn(Optional.empty());

      Optional<UserInfo> result = userService.getUserById("user-1");

      assertThat(result).isEmpty();
      verify(directory).byId("user-1");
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

    @Test
    void directoryMiss_returnsEmpty() throws Exception {
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(directory.byId("user-1")).thenReturn(Optional.empty());

      Optional<UserInfo> result = userService.getUserById("user-1");

      assertThat(result).isEmpty();
      verify(userInfoCache, never()).put(any(), any(), any());
    }

    @Test
    void cacheDisabled_directoryResultNotCached() throws Exception {
      when(userInfoCache.isCacheEnabled()).thenReturn(false);
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(directory.byId("user-1")).thenReturn(Optional.empty());

      Optional<UserInfo> result = userService.getUserById("user-1");

      assertThat(result).isEmpty();
      verify(userInfoCache, never()).put(any(), any(), any());
    }
  }

  @Nested
  class DirectoryFailureTests {

    @Test
    void getUserMyself_propagatesDirectoryException() {
      when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
      when(directory.byToken("token-1")).thenThrow(new DirectoryException("ldap down", null));

      assertThatThrownBy(() -> userService.getUserMyself("token-1"))
          .isInstanceOf(DirectoryException.class);
      verify(userMyselfCache, never()).put(any(), any(), any(), anyLong());
    }

    @Test
    void getUserById_propagatesDirectoryException() {
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(directory.byId("user-1")).thenThrow(new DirectoryException("ldap down", null));

      assertThatThrownBy(() -> userService.getUserById("user-1"))
          .isInstanceOf(DirectoryException.class);
      verify(userInfoCache, never()).put(any(), any(), any());
    }

    @Test
    void getUserByEmail_propagatesDirectoryException() {
      when(userInfoCache.getByEmail("user@example.com")).thenReturn(Optional.empty());
      when(directory.byEmail("user@example.com"))
          .thenThrow(new DirectoryException("ldap down", null));

      assertThatThrownBy(() -> userService.getUserByEmail("user@example.com"))
          .isInstanceOf(DirectoryException.class);
      verify(userInfoCache, never()).put(any(), any(), any());
    }

    @Test
    void getUserByEmail_propagatesIllegalArgumentException() {
      when(userInfoCache.getByEmail("bad")).thenReturn(Optional.empty());
      when(directory.byEmail("bad")).thenThrow(new IllegalArgumentException("not an email"));

      assertThatThrownBy(() -> userService.getUserByEmail("bad"))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  class GetUserByEmailTests {

    @Test
    void returnsCachedResultWhenCacheHit() {
      UserInfo userInfo = sampleUserInfo();
      when(userInfoCache.getByEmail("user@example.com")).thenReturn(Optional.of(userInfo));

      Optional<UserInfo> result = userService.getUserByEmail("user@example.com");

      assertThat(result).contains(userInfo);
      verify(directory, never()).byEmail(any());
    }

    @Test
    void cacheMiss_callsDirectory() throws Exception {
      when(userInfoCache.getByEmail("user@example.com")).thenReturn(Optional.empty());
      when(directory.byEmail("user@example.com")).thenReturn(Optional.empty());

      Optional<UserInfo> result = userService.getUserByEmail("user@example.com");

      assertThat(result).isEmpty();
      verify(directory).byEmail("user@example.com");
    }

    @Test
    void directorySuccess_cachesAndReturnsUserInfo() throws Exception {
      when(userInfoCache.getByEmail("user@example.com")).thenReturn(Optional.empty());
      when(directory.byEmail("user@example.com")).thenReturn(Optional.of(entry(sampleUserInfo())));

      Optional<UserInfo> result = userService.getUserByEmail("user@example.com");

      assertThat(result).isPresent();
      assertThat(result.get().email()).isEqualTo("user@example.com");
      assertThat(result.get().cosId()).isEqualTo("cos-1");
      assertThat(result.get().domainId()).isEqualTo("dom-1");
      verify(userInfoCache).put(any(UserInfo.class), any(), any());
    }

    @Test
    void directoryMiss_returnsEmpty() throws Exception {
      when(userInfoCache.getByEmail("user@example.com")).thenReturn(Optional.empty());
      when(directory.byEmail("user@example.com")).thenReturn(Optional.empty());

      Optional<UserInfo> result = userService.getUserByEmail("user@example.com");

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
    void cacheMiss_usesBatchLookup() throws Exception {
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(directory.byIds(List.of("user-1"))).thenReturn(entries(sampleUserInfo()));

      List<UserInfo> result = userService.getUsers(List.of("user-1"));

      assertThat(result).hasSize(1);
      assertThat(result.get(0).userId()).isEqualTo("user-1");
      assertThat(result.get(0).cosId()).isEqualTo("cos-1");
      assertThat(result.get(0).domainId()).isEqualTo("dom-1");
    }

    @Test
    void deduplicatesUserIds() throws Exception {
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(directory.byIds(List.of("user-1"))).thenReturn(entries(sampleUserInfo()));

      List<UserInfo> result = userService.getUsers(List.of("user-1", "user-1"));

      assertThat(result).hasSize(1);
    }

    @Test
    void batchFailure_propagatesDirectoryException() {
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
      when(directory.byIds(any())).thenThrow(new DirectoryException("ldap down", null));

      assertThatThrownBy(() -> userService.getUsers(List.of("user-1")))
          .isInstanceOf(DirectoryException.class);
      verify(userInfoCache, never()).put(any(), any(), any());
    }

    @Test
    void onlyMissesAreSentToTheDirectory() {
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.of(sampleUserInfo()));
      when(userInfoCache.getByUserId("user-2")).thenReturn(Optional.empty());
      when(directory.byIds(List.of("user-2"))).thenReturn(entries());

      userService.getUsers(List.of("user-1", "user-2"));

      verify(directory).byIds(List.of("user-2"));
    }

    @Test
    void returnsOnlyFoundUsers() {
      when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.of(sampleUserInfo()));
      when(userInfoCache.getByUserId("user-not-found")).thenReturn(Optional.empty());
      when(directory.byIds(List.of("user-not-found"))).thenReturn(entries());

      List<UserInfo> result = userService.getUsers(List.of("user-1", "user-not-found"));

      assertThat(result).hasSize(1);
      assertThat(result.get(0).userId()).isEqualTo("user-1");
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
      when(directory.byIds(List.of("user-1", "user-3"))).thenReturn(entries(u3, u1));

      List<UserInfo> result = userService.getUsers(List.of("user-1", "user-2", "user-3"));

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
    void aNonRevokedCachedResultIsServed() {
      UserService service =
          new UserService(
              directory,
              userInfoCache,
              userMyselfCache,
              LdapSettings.defaults(),
              (token, calendarResource) -> false);
      when(userMyselfCache.getByToken("t")).thenReturn(Optional.of(myself()));

      assertThat(service.getUserMyself("t")).contains(myself());
      verifyNoInteractions(directory);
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
