// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.user_management.cache.UserInfoCache;
import com.zextras.carbonio.user_management.cache.UserMyselfCache;
import com.zextras.carbonio.user_management.metrics.UserManagementMetrics;
import com.zextras.carbonio.user_management.record.UserInfo;
import com.zextras.mailbox.client.MailboxClientException;
import com.zextras.mailbox.client.MailboxServerException;
import com.zextras.mailbox.client.internal.AccountInfo;
import com.zextras.mailbox.client.internal.AccountStatus;
import com.zextras.mailbox.client.internal.MailboxInternalApiClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.context.ManagedExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UserServiceMetricsTest {

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private MailboxInternalApiClient internalClient;
  private UserInfoCache userInfoCache;
  private UserMyselfCache userMyselfCache;
  private UserService userService;

  @BeforeEach
  void setUp() {
    internalClient = mock(MailboxInternalApiClient.class);
    userInfoCache = mock(UserInfoCache.class);
    userMyselfCache = mock(UserMyselfCache.class);
    when(userInfoCache.isCacheEnabled()).thenReturn(true);
    when(userMyselfCache.isCacheEnabled()).thenReturn(true);
    when(userInfoCache.getByUserId(org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(Optional.empty());
    when(userInfoCache.getByEmail(org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(Optional.empty());
    when(userMyselfCache.getByToken(org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(Optional.empty());
    userService =
        new UserService(
            internalClient,
            userInfoCache,
            userMyselfCache,
            ManagedExecutor.builder().build(),
            new UserManagementMetrics(registry));
  }

  @Test
  void everySeriesExistsAtZeroFromStartup() {
    assertThat(registry.find(UserManagementMetrics.MAILBOX_CALLS).timers()).hasSize(16);
    assertThat(registry.find(UserManagementMetrics.CACHE_LOOKUPS).counters()).hasSize(9);
    assertThat(registry.find(UserManagementMetrics.MAILBOX_CALLS).timers())
        .allSatisfy(t -> assertThat(t.count()).isZero());
  }

  @Test
  void successfulMailboxCallIsCountedAsSuccessAndCacheMiss() throws Exception {
    when(internalClient.getAccountInfo("user-1")).thenReturn(accountInfo("user-1"));

    assertThat(userService.getUserById("user-1")).isPresent();

    assertThat(calls("id", "success")).isEqualTo(1);
    assertThat(calls("id", "rejected")).isZero();
    assertThat(lookups("id", "miss")).isEqualTo(1);
    assertThat(lookups("id", "hit")).isZero();
  }

  @Test
  void mailboxAnsweringAnErrorIsRejectedAndUnreachableMailboxIsIoError() throws Exception {
    when(internalClient.getMyAccountInfo("bad-token"))
        .thenThrow(new MailboxServerException("401"));
    when(internalClient.getAccountByEmail("a@example.com"))
        .thenThrow(new MailboxClientException("connection refused"));

    assertThat(userService.getUserMyself("bad-token", false)).isEmpty();
    assertThat(userService.getUserByEmail("a@example.com")).isEmpty();

    assertThat(calls("myself", "rejected")).isEqualTo(1);
    assertThat(calls("email", "io_error")).isEqualTo(1);
    assertThat(calls("myself", "success")).isZero();
  }

  @Test
  void cacheHitDoesNotCallMailbox() {
    when(userInfoCache.getByUserId("user-1")).thenReturn(Optional.of(userInfo()));

    assertThat(userService.getUserById("user-1")).isPresent();

    assertThat(lookups("id", "hit")).isEqualTo(1);
    assertThat(lookups("id", "miss")).isZero();
    assertThat(registry.find(UserManagementMetrics.MAILBOX_CALLS).timers())
        .allSatisfy(t -> assertThat(t.count()).isZero());
  }

  @Test
  void bypassIsCountedSeparatelyFromHitsAndMisses() throws Exception {
    when(internalClient.getMyAccountInfo("token-1")).thenReturn(accountInfo("user-1"));

    userService.getUserMyself("token-1", true);

    assertThat(lookups("myself", "bypass")).isEqualTo(1);
    assertThat(lookups("myself", "miss")).isZero();
    assertThat(calls("myself", "success")).isEqualTo(1);
  }

  @Test
  void batchCountsEveryIdAsLookupAndOneMailboxCall() throws Exception {
    when(userInfoCache.getByUserId("cached")).thenReturn(Optional.of(userInfo()));
    when(internalClient.batchGetAccountsByIds(List.of("user-2", "user-3")))
        .thenReturn(List.of(accountInfo("user-2"), accountInfo("user-3")));

    assertThat(userService.getUsers(List.of("cached", "user-2", "user-3"))).hasSize(3);

    assertThat(lookups("batch", "hit")).isEqualTo(1);
    assertThat(lookups("batch", "miss")).isEqualTo(2);
    assertThat(calls("batch", "success")).isEqualTo(1);
  }

  private double calls(String operation, String outcome) {
    return registry
        .get(UserManagementMetrics.MAILBOX_CALLS)
        .tag("operation", operation)
        .tag("outcome", outcome)
        .timer()
        .count();
  }

  private double lookups(String operation, String result) {
    return registry
        .get(UserManagementMetrics.CACHE_LOOKUPS)
        .tag("operation", operation)
        .tag("result", result)
        .counter()
        .count();
  }

  private UserInfo userInfo() {
    return new UserInfo(
        "user-1", "user@example.com", "Test", "example.com", "ACTIVE", "INTERNAL", "c", "d", false);
  }

  private AccountInfo accountInfo(String id) {
    return new AccountInfo(
        id,
        id + "@example.com",
        "Test User",
        "cos-1",
        "dom-1",
        "example.com",
        AccountStatus.active,
        false,
        false,
        false,
        "en",
        Map.of(),
        Map.of(),
        3_600_000L);
  }
}
