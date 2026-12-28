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

import com.zextras.carbonio.user_management.auth.RedisSettings;
import com.zextras.carbonio.user_management.cache.UserInfoCache;
import com.zextras.carbonio.user_management.cache.UserMyselfCache;
import com.zextras.carbonio.user_management.ldap.DirectoryException;
import com.zextras.carbonio.user_management.ldap.LdapSettings;
import com.zextras.carbonio.user_management.logging.LogCapture;
import com.zextras.carbonio.user_management.record.UserInfo;
import com.zextras.carbonio.user_management.record.UserMyself;
import com.zextras.carbonio.user_management.rest.UserResource;
import com.zextras.carbonio.user_management.service.UserDirectory.UserEntry;
import com.zextras.carbonio.user_management.testsupport.Concurrency;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests for the request coalescing behavior in UserService. Concurrent calls for the same key
 * should result in a single directory call.
 */
class UserServiceCoalesceTest {

  @RegisterExtension final Concurrency concurrency = new Concurrency();

  private UserDirectory directory;
  private UserInfoCache userInfoCache;
  private UserMyselfCache userMyselfCache;
  private UserService userService;

  @BeforeEach
  void setUp() {
    directory = mock(UserDirectory.class);
    when(directory.normalizeEmail(any())).thenAnswer(i -> i.getArgument(0));
    userInfoCache = mock(UserInfoCache.class);
    userMyselfCache = mock(UserMyselfCache.class);
    when(userInfoCache.isCacheEnabled()).thenReturn(true);
    when(userMyselfCache.isCacheEnabled()).thenReturn(true);
    userService =
        new UserService(directory, userInfoCache, userMyselfCache, LdapSettings.defaults());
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
        concurrency.onThread(() -> userService.getUserById("user-1"));

    // Wait for the directory to be entered by first call
    Concurrency.await(apiStarted);

    // Launch second call — should coalesce with the first
    CompletableFuture<Optional<UserInfo>> call2 =
        concurrency.onThread(() -> userService.getUserById("user-1"));

    // Give call2 time to reach coalesce and find existing inflight future
    concurrency.awaitBlocked(2);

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

  private static Optional<Object> blockUntil(CountDownLatch started, CountDownLatch release)
      throws InterruptedException {
    started.countDown();
    release.await(10, TimeUnit.SECONDS);
    return Optional.empty();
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
        concurrency.onThread(() -> service.getUserById("user-1"));
    Concurrency.await(leaderStarted);

    assertThatThrownBy(() -> service.getUserById("user-1")).isInstanceOf(DirectoryException.class);
    assertThatThrownBy(() -> service.getUserById("user-1")).isInstanceOf(DirectoryException.class);
    release.countDown();
    leader.get(10, TimeUnit.SECONDS);

    assertThat(loads.get()).isEqualTo(1);
  }

  @Test
  void aMyselfWaiterAlsoWaitsForTheRedisCheckOfTheLeader() throws Exception {
    UserService service =
        new UserService(
            directory,
            userInfoCache,
            userMyselfCache,
            Duration.ofMillis(100),
            Duration.ofSeconds(10),
            TokenRevocation.NEVER);
    when(userMyselfCache.getByToken("t")).thenReturn(Optional.empty());
    CountDownLatch leaderStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    when(directory.byToken("t")).thenAnswer(inv -> blockUntil(leaderStarted, release));

    CompletableFuture<Optional<UserMyself>> leader =
        concurrency.onThread(() -> service.getUserMyself("t"));
    Concurrency.await(leaderStarted);
    CompletableFuture<Optional<UserMyself>> waiter =
        concurrency.onThread(() -> service.getUserMyself("t"));
    concurrency.awaitBlocked(2);
    Thread.sleep(300);
    release.countDown();

    assertThat(leader.get(10, TimeUnit.SECONDS)).isEmpty();
    assertThat(waiter.get(10, TimeUnit.SECONDS)).isEmpty();
    verify(directory, times(1)).byToken("t");
  }

  @Test
  void theMyselfBudgetAddsTheRedisWaitAndResponseTimeoutToTheLdapBudget() {
    assertThat(UserService.myselfWaitBudget(LdapSettings.defaults(), RedisSettings.defaults()))
        .isEqualTo(Duration.ofMillis(9_000));
    assertThat(
            UserService.myselfWaitBudget(
                new LdapSettings(5, 2_000, 3_000, 3_000), new RedisSettings(8, 10_000, 1_000, 700)))
        .isEqualTo(Duration.ofMillis(17_700));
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
        concurrency.onThread(() -> userService.getUserById("user-1"));
    Concurrency.await(leaderStarted);
    CompletableFuture<Optional<UserInfo>> waiter =
        concurrency.onThread(() -> userService.getUserById("user-1"));
    concurrency.awaitBlocked(2);
    release.countDown();

    assertThatThrownBy(() -> leader.get(10, TimeUnit.SECONDS))
        .hasCauseInstanceOf(DirectoryException.class);
    assertThatThrownBy(() -> waiter.get(10, TimeUnit.SECONDS))
        .hasCauseInstanceOf(DirectoryException.class);
    verify(directory, times(1)).byId("user-1");
  }

  @Test
  void theLeaderChecksTheCacheAgainBeforeLoading() {
    UserInfo cached = userInfo("user-1", "u@x.com");
    when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.empty(), Optional.of(cached));

    Optional<UserInfo> result = userService.getUserById("user-1");

    assertThat(result).contains(cached);
    verify(directory, never()).byId(any());
  }

  enum Secret {
    MYSELF,
    EMAIL
  }

  @ParameterizedTest
  @EnumSource(Secret.class)
  void aWaiterTimeoutNeverCarriesTheTokenOrTheAddress(Secret secret) throws Exception {
    boolean myself = secret == Secret.MYSELF;
    String key = myself ? "ZX-SECRET-AUTH-TOKEN-0123456789abcdef" : "private.person@example.com";
    String hidden = myself ? key : "private.person";
    String message =
        myself
            ? "Timed out waiting for the in-flight load of myself"
            : "Timed out waiting for the in-flight load of email";
    UserService service = serviceWithBudget(200);
    UserResource resource = new UserResource(service);
    when(userMyselfCache.getByToken(key)).thenReturn(Optional.empty());
    when(userInfoCache.getByEmail(key)).thenReturn(Optional.empty());
    CountDownLatch leaderStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    when(directory.byToken(key)).thenAnswer(inv -> blockUntil(leaderStarted, release));
    when(directory.byEmail(key)).thenAnswer(inv -> blockUntil(leaderStarted, release));
    Runnable load = myself ? () -> service.getUserMyself(key) : () -> service.getUserByEmail(key);
    CompletableFuture<Void> leader = concurrency.onThread(load);
    Concurrency.await(leaderStarted);

    try (LogCapture logs = new LogCapture()) {
      assertThatThrownBy(load::run).isInstanceOf(DirectoryException.class).hasMessage(message);
      int status =
          myself ? resource.getMyself(key).getStatus() : resource.getByEmail(key).getStatus();
      assertThat(status).isEqualTo(424);

      assertThat(logs.lines())
          .anyMatch(line -> line.contains(message))
          .noneMatch(line -> line.contains(hidden));
    } finally {
      release.countDown();
      leader.get(10, TimeUnit.SECONDS);
    }
  }
}
