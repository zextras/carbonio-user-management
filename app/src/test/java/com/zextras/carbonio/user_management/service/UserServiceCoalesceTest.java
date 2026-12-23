// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.user_management.cache.UserInfoCache;
import com.zextras.carbonio.user_management.cache.UserMyselfCache;
import com.zextras.carbonio.user_management.ldap.DirectoryException;
import com.zextras.carbonio.user_management.ldap.LdapSettings;
import com.zextras.carbonio.user_management.logging.LogCapture;
import com.zextras.carbonio.user_management.record.UserInfo;
import com.zextras.carbonio.user_management.rest.UserResource;
import com.zextras.carbonio.user_management.service.UserDirectory.UserEntry;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests for the request coalescing behavior in UserService. Concurrent calls for the same key
 * should result in a single directory call.
 */
class UserServiceCoalesceTest {

  private UserDirectory directory;
  private UserInfoCache userInfoCache;
  private UserMyselfCache userMyselfCache;
  private UserService userService;
  private CompletableFuture<?> pendingLeader;
  private CountDownLatch pendingRelease;

  @BeforeEach
  void setUp() {
    directory = mock(UserDirectory.class);
    when(directory.normalizeEmail(any())).thenAnswer(i -> i.getArgument(0));
    userInfoCache = mock(UserInfoCache.class);
    userMyselfCache = mock(UserMyselfCache.class);
    when(userInfoCache.isCacheEnabled()).thenReturn(true);
    when(userMyselfCache.isCacheEnabled()).thenReturn(true);
    userService = new UserService(directory, userInfoCache, userMyselfCache, LdapSettings.defaults());
  }

  private UserInfo userInfo(String userId, String email) {
    return new UserInfo(
        userId, email, "Test User", "example.com", "ACTIVE", "INTERNAL", "cos-1", "dom-1", false);
  }

  @Test
  void concurrentGetUserByIdCallsCoalesceIntoSingleDirectoryCall() throws Exception {
    // Cache miss
    when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());

    CountDownLatch apiStarted = new CountDownLatch(1);
    CountDownLatch apiProceed = new CountDownLatch(1);
    AtomicInteger apiCallCount = new AtomicInteger(0);

    UserInfo response = userInfo("user-1", "u@x.com");
    when(directory.byId("user-1"))
        .thenAnswer(
            inv -> {
              apiCallCount.incrementAndGet();
              apiStarted.countDown();
              apiProceed.await(10, TimeUnit.SECONDS);
              return Optional.of(new UserEntry(response, List.of(), Duration.ofMinutes(15)));
            });

    // Launch first call
    CompletableFuture<Optional<UserInfo>> call1 =
        CompletableFuture.supplyAsync(() -> userService.getUserById("user-1"));

    // Wait for the directory to be entered by first call
    assertThat(apiStarted.await(10, TimeUnit.SECONDS)).isTrue();

    // Launch second call — should coalesce with the first
    CompletableFuture<Optional<UserInfo>> call2 =
        CompletableFuture.supplyAsync(() -> userService.getUserById("user-1"));

    // Give call2 time to reach coalesce and find existing inflight future
    Thread.sleep(200);

    // Release the directory
    apiProceed.countDown();

    // Both calls should complete with a result
    Optional<UserInfo> result1 = call1.get(10, TimeUnit.SECONDS);
    Optional<UserInfo> result2 = call2.get(10, TimeUnit.SECONDS);

    assertThat(result1).isPresent();
    assertThat(result2).isPresent();
    assertThat(result1.get().userId()).isEqualTo("user-1");
    assertThat(result2.get().userId()).isEqualTo("user-1");

    // Directory should have been called exactly once
    assertThat(apiCallCount.get()).isEqualTo(1);
  }

  @Test
  void differentUserIdsDontCoalesce() throws Exception {
    // Cache miss for both
    when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
    when(userInfoCache.getByUserId("user-2")).thenReturn(Optional.empty());

    UserInfo response1 = userInfo("user-1", "u1@x.com");
    UserInfo response2 = userInfo("user-2", "u2@x.com");

    AtomicInteger callCount = new AtomicInteger(0);
    when(directory.byId("user-1"))
        .thenReturn(Optional.of(new UserEntry(response1, List.of(), Duration.ofMinutes(15))));
    when(directory.byId("user-2"))
        .thenReturn(Optional.of(new UserEntry(response2, List.of(), Duration.ofMinutes(15))));

    // Launch both calls in parallel
    CompletableFuture<Optional<UserInfo>> call1 =
        CompletableFuture.supplyAsync(() -> userService.getUserById("user-1"));
    CompletableFuture<Optional<UserInfo>> call2 =
        CompletableFuture.supplyAsync(() -> userService.getUserById("user-2"));

    Optional<UserInfo> result1 = call1.get(10, TimeUnit.SECONDS);
    Optional<UserInfo> result2 = call2.get(10, TimeUnit.SECONDS);

    assertThat(result1).isPresent();
    assertThat(result2).isPresent();

    // Both should have made independent directory calls
    verify(directory, times(1)).byId("user-1");
    verify(directory, times(1)).byId("user-2");
  }

  private UserService serviceWithBudget(long millis) {
    return new UserService(directory, userInfoCache, userMyselfCache, Duration.ofMillis(millis));
  }

  @Test
  void aWaiterNeverRunsTheLoaderWhenTheLeaderIsSlow() throws Exception {
    UserService service = serviceWithBudget(300);
    when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
    CountDownLatch leaderStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger loads = new AtomicInteger();
    when(directory.byId("user-1"))
        .thenAnswer(
            inv -> {
              loads.incrementAndGet();
              leaderStarted.countDown();
              release.await(10, TimeUnit.SECONDS);
              return Optional.of(
                  new UserEntry(userInfo("user-1", "u@x.com"), List.of(), Duration.ofMinutes(15)));
            });

    CompletableFuture<Optional<UserInfo>> leader =
        CompletableFuture.supplyAsync(() -> service.getUserById("user-1"));
    assertThat(leaderStarted.await(10, TimeUnit.SECONDS)).isTrue();

    assertThatThrownBy(() -> service.getUserById("user-1")).isInstanceOf(DirectoryException.class);
    assertThatThrownBy(() -> service.getUserById("user-1")).isInstanceOf(DirectoryException.class);
    release.countDown();
    leader.get(10, TimeUnit.SECONDS);

    assertThat(loads.get()).isEqualTo(1);
  }

  @Test
  void aWaiterGetsTheFailureOfTheLeader() throws Exception {
    when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
    CountDownLatch leaderStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    when(directory.byId("user-1"))
        .thenAnswer(
            inv -> {
              leaderStarted.countDown();
              release.await(10, TimeUnit.SECONDS);
              throw new DirectoryException("ldap down", null);
            });

    CompletableFuture<Optional<UserInfo>> leader =
        CompletableFuture.supplyAsync(() -> userService.getUserById("user-1"));
    assertThat(leaderStarted.await(10, TimeUnit.SECONDS)).isTrue();
    CompletableFuture<Optional<UserInfo>> waiter =
        CompletableFuture.supplyAsync(() -> userService.getUserById("user-1"));
    Thread.sleep(200);
    release.countDown();

    assertThatThrownBy(() -> leader.get(10, TimeUnit.SECONDS))
        .hasCauseInstanceOf(DirectoryException.class);
    assertThatThrownBy(() -> waiter.get(10, TimeUnit.SECONDS))
        .hasCauseInstanceOf(DirectoryException.class);
    verify(directory, times(1)).byId("user-1");
  }

  @Test
  void theWaiterBudgetFollowsTheConfiguredLdapSettings() throws Exception {
    UserService service =
        new UserService(
            directory, userInfoCache, userMyselfCache, new LdapSettings(5, 100, 3_000, 100));
    when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
    CountDownLatch leaderStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    when(directory.byId("user-1"))
        .thenAnswer(
            inv -> {
              leaderStarted.countDown();
              release.await(30, TimeUnit.SECONDS);
              return Optional.empty();
            });
    CompletableFuture<?> leader =
        CompletableFuture.supplyAsync(() -> service.getUserById("user-1"));
    assertThat(leaderStarted.await(10, TimeUnit.SECONDS)).isTrue();

    long start = System.nanoTime();
    assertThatThrownBy(() -> service.getUserById("user-1")).isInstanceOf(DirectoryException.class);
    long waitedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    release.countDown();
    leader.get(10, TimeUnit.SECONDS);

    assertThat(waitedMillis).isBetween(2_100L, 4_000L);
  }

  @Test
  void theLeaderChecksTheCacheAgainBeforeLoading() {
    UserInfo cached = userInfo("user-1", "u@x.com");
    when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty(), Optional.of(cached));

    Optional<UserInfo> result = userService.getUserById("user-1");

    assertThat(result).contains(cached);
    verify(directory, never()).byId(any());
  }

  @Test
  void theLeaderOfAnEmailLoadChecksTheCacheAgainBeforeLoading() {
    UserInfo cached = userInfo("user-1", "u@x.com");
    when(userInfoCache.getByEmail("u@x.com")).thenReturn(Optional.empty(), Optional.of(cached));

    assertThat(userService.getUserByEmail("u@x.com")).contains(cached);
    verify(directory, never()).byEmail(any());
  }

  @Test
  void twoMyselfRequestsOfTheSameTokenShareTheInFlightLoad() throws Exception {
    UserResource resource = new UserResource(userService);
    when(userMyselfCache.getByToken("token-1")).thenReturn(Optional.empty());
    CountDownLatch leaderStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger loads = new AtomicInteger();
    when(directory.byToken("token-1"))
        .thenAnswer(
            inv -> {
              loads.incrementAndGet();
              leaderStarted.countDown();
              release.await(10, TimeUnit.SECONDS);
              return Optional.empty();
            });

    CompletableFuture<?> first =
        CompletableFuture.supplyAsync(() -> resource.getMyself("token-1"));
    assertThat(leaderStarted.await(10, TimeUnit.SECONDS)).isTrue();
    CompletableFuture<?> second =
        CompletableFuture.supplyAsync(() -> resource.getMyself("token-1"));
    Thread.sleep(200);
    release.countDown();
    first.get(10, TimeUnit.SECONDS);
    second.get(10, TimeUnit.SECONDS);

    assertThat(loads.get()).isEqualTo(1);
  }

  private void holdLeader(Runnable leaderCall, CountDownLatch leaderStarted, CountDownLatch release)
      throws Exception {
    CompletableFuture<?> leader = CompletableFuture.runAsync(leaderCall);
    assertThat(leaderStarted.await(10, TimeUnit.SECONDS)).isTrue();
    this.pendingLeader = leader;
    this.pendingRelease = release;
  }

  private void finishLeader() throws Exception {
    pendingRelease.countDown();
    pendingLeader.get(10, TimeUnit.SECONDS);
  }

  @Test
  void aMyselfWaiterTimeoutNeverCarriesTheTokenInTheMessageOrTheLogs() throws Exception {
    String token = "ZX-SECRET-AUTH-TOKEN-0123456789abcdef";
    UserService service = serviceWithBudget(200);
    UserResource resource = new UserResource(service);
    when(userMyselfCache.getByToken(token)).thenReturn(Optional.empty());
    CountDownLatch leaderStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    when(directory.byToken(token))
        .thenAnswer(
            inv -> {
              leaderStarted.countDown();
              release.await(10, TimeUnit.SECONDS);
              return Optional.empty();
            });
    holdLeader(() -> service.getUserMyself(token), leaderStarted, release);

    try (LogCapture logs = new LogCapture()) {
      assertThatThrownBy(() -> service.getUserMyself(token))
          .isInstanceOf(DirectoryException.class)
          .hasMessage("Timed out waiting for the in-flight load of myself");
      assertThat(resource.getMyself(token).getStatus()).isEqualTo(424);

      assertThat(logs.lines())
          .anyMatch(line -> line.contains("Timed out waiting for the in-flight load of myself"))
          .noneMatch(line -> line.contains(token));
    } finally {
      finishLeader();
    }
  }

  @Test
  void anEmailWaiterTimeoutNeverCarriesTheAddressInTheMessageOrTheLogs() throws Exception {
    String email = "private.person@example.com";
    UserService service = serviceWithBudget(200);
    UserResource resource = new UserResource(service);
    when(userInfoCache.getByEmail(email)).thenReturn(Optional.empty());
    CountDownLatch leaderStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    when(directory.byEmail(email))
        .thenAnswer(
            inv -> {
              leaderStarted.countDown();
              release.await(10, TimeUnit.SECONDS);
              return Optional.empty();
            });
    holdLeader(() -> service.getUserByEmail(email), leaderStarted, release);

    try (LogCapture logs = new LogCapture()) {
      assertThatThrownBy(() -> service.getUserByEmail(email))
          .isInstanceOf(DirectoryException.class)
          .hasMessage("Timed out waiting for the in-flight load of email");
      assertThat(resource.getByEmail(email).getStatus()).isEqualTo(424);

      assertThat(logs.lines())
          .anyMatch(line -> line.contains("Timed out waiting for the in-flight load of email"))
          .noneMatch(line -> line.contains("private.person"));
    } finally {
      finishLeader();
    }
  }

  @Test
  void anIdWaiterTimeoutNamesTheIdButNothingElse() throws Exception {
    UserService service = serviceWithBudget(200);
    when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty());
    CountDownLatch leaderStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    when(directory.byId("user-1"))
        .thenAnswer(
            inv -> {
              leaderStarted.countDown();
              release.await(10, TimeUnit.SECONDS);
              return Optional.empty();
            });
    holdLeader(() -> service.getUserById("user-1"), leaderStarted, release);

    try {
      assertThatThrownBy(() -> service.getUserById("user-1"))
          .isInstanceOf(DirectoryException.class)
          .hasMessage("Timed out waiting for the in-flight load of id user-1");
    } finally {
      finishLeader();
    }
  }
}
