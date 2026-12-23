// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import com.zextras.carbonio.user_management.record.UserInfo;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UserInfoCacheTest {

  private static final long DEFAULT_TTL_SECONDS = 900;

  private AtomicLong currentTime;
  private UserInfoCache cache;

  @BeforeEach
  void setUp() {
    currentTime = new AtomicLong(0);
    Ticker ticker = currentTime::get;
    cache = new UserInfoCache(TestCacheSettings.of(DEFAULT_TTL_SECONDS, ticker), ticker);
  }

  private static void putDefault(UserInfoCache target, UserInfo user) {
    putDefault(target, user, List.of());
  }

  private static void putDefault(UserInfoCache target, UserInfo user, Collection<String> aliases) {
    target.put(user, aliases, Duration.ofSeconds(DEFAULT_TTL_SECONDS));
  }

  private UserInfo sampleUser(String id, String email) {
    return new UserInfo(
        id, email, "Full Name", "example.com", "ACTIVE", "INTERNAL", "cos-1", "dom-1", false);
  }

  @Test
  void putAndGetByUserId() {
    UserInfo user = sampleUser("user-1", "user@example.com");
    putDefault(cache, user);

    assertThat(cache.getByUserId("user-1")).contains(user);
  }

  @Test
  void getByUserIdReturnsEmptyWhenNotPresent() {
    assertThat(cache.getByUserId("nonexistent")).isEmpty();
  }

  @Test
  void putAndGetByEmail() {
    UserInfo user = sampleUser("user-1", "user@example.com");
    putDefault(cache, user);

    assertThat(cache.getByEmail("user@example.com")).contains(user);
  }

  @Test
  void getByEmailReturnsEmptyWhenNotPresent() {
    assertThat(cache.getByEmail("notfound@example.com")).isEmpty();
  }

  @Test
  void entryAvailableBeforeExpiryAndGoneAfter() {
    UserInfo user = sampleUser("user-1", "user@example.com");
    putDefault(cache, user);

    // TTL - 100s → still in cache (both access paths)
    currentTime.set(TimeUnit.SECONDS.toNanos(DEFAULT_TTL_SECONDS - 100));
    assertThat(cache.getByUserId("user-1")).contains(user);
    assertThat(cache.getByEmail("user@example.com")).contains(user);

    // TTL + 1s → expired (both access paths)
    currentTime.set(TimeUnit.SECONDS.toNanos(DEFAULT_TTL_SECONDS + 1));
    assertThat(cache.getByUserId("user-1")).isEmpty();
    assertThat(cache.getByEmail("user@example.com")).isEmpty();
  }

  @Test
  void removalListenerCleansEmailIndex() {
    UserInfo user = sampleUser("user-1", "user@example.com");
    putDefault(cache, user);

    cache.invalidate("user-1");
    cache.getByUserId("user-1");

    assertThat(cache.getByEmail("user@example.com")).isEmpty();
  }

  @Test
  void emailIndexSurvivesAReputAfterExpiry() {
    UserInfo user = sampleUser("user-1", "user@example.com");
    putDefault(cache, user);
    currentTime.set(TimeUnit.SECONDS.toNanos(DEFAULT_TTL_SECONDS + 1));
    assertThat(cache.getByUserId("user-1")).isEmpty();

    putDefault(cache, user);
    ForkJoinPool.commonPool().awaitQuiescence(5, TimeUnit.SECONDS);

    assertThat(cache.getByEmail("user@example.com")).contains(user);
  }

  @Test
  void holdsAtMostTheConfiguredNumberOfEntries() {
    UserInfoCache small =
        new UserInfoCache(
            TestCacheSettings.of(DEFAULT_TTL_SECONDS, 2, currentTime::get), currentTime::get);
    for (int i = 0; i < 10; i++) {
      putDefault(small, sampleUser("user-" + i, "user" + i + "@example.com"));
    }

    long held = 0;
    for (int i = 0; i < 10; i++) {
      boolean byId = small.getByUserId("user-" + i).isPresent();
      assertThat(small.getByEmail("user" + i + "@example.com").isPresent()).isEqualTo(byId);
      held += byId ? 1 : 0;
    }
    assertThat(held).isLessThanOrEqualTo(2);
  }

  @Test
  void renamedUserIsNotFoundByTheOldEmail() {
    putDefault(cache, sampleUser("user-1", "old@example.com"));
    putDefault(cache, sampleUser("user-1", "new@example.com"));

    assertThat(cache.getByEmail("old@example.com")).isEmpty();
    assertThat(cache.getByEmail("new@example.com")).isPresent();
  }

  @Test
  void updateResetsTtl() {
    UserInfo user1 = sampleUser("user-1", "user@example.com");
    putDefault(cache, user1);

    currentTime.set(TimeUnit.SECONDS.toNanos(DEFAULT_TTL_SECONDS - 100));

    UserInfo user1Updated =
        new UserInfo(
            "user-1",
            "user@example.com",
            "Updated Name",
            "example.com",
            "ACTIVE",
            "INTERNAL",
            "cos-1",
            "dom-1",
            false);
    putDefault(cache, user1Updated);

    // TTL + 1s from original put, but only 101s from re-put → still alive
    currentTime.set(TimeUnit.SECONDS.toNanos(DEFAULT_TTL_SECONDS + 1));
    assertThat(cache.getByUserId("user-1")).contains(user1Updated);

    // 2 TTL + 1s from original put, TTL + 101s from re-put → expired
    currentTime.set(TimeUnit.SECONDS.toNanos(2 * DEFAULT_TTL_SECONDS + 1));
    assertThat(cache.getByUserId("user-1")).isEmpty();
  }

  @Test
  void isCacheEnabled_returnsTrueWhenTtlPositive() {
    assertThat(cache.isCacheEnabled()).isTrue();
  }

  @Test
  void isCacheEnabled_returnsFalseWhenTtlZero() {
    UserInfoCache zeroCache =
        new UserInfoCache(TestCacheSettings.of(0, currentTime::get), currentTime::get);

    assertThat(zeroCache.isCacheEnabled()).isFalse();
  }

  @Test
  void isCacheEnabled_returnsFalseWhenTtlNegative() {
    UserInfoCache negative =
        new UserInfoCache(TestCacheSettings.of(-1, currentTime::get), currentTime::get);

    assertThat(negative.isCacheEnabled()).isFalse();
  }

  @Test
  void customTtlOverridesDefault() {
    long customTtlSeconds = 21600;
    UserInfoCache customCache =
        new UserInfoCache(
            TestCacheSettings.of(customTtlSeconds, currentTime::get), currentTime::get);

    customCache.put(
        sampleUser("user-1", "u@x.com"), List.of(), Duration.ofSeconds(customTtlSeconds));

    currentTime.set(TimeUnit.SECONDS.toNanos(customTtlSeconds - 1));
    assertThat(customCache.getByUserId("user-1")).isPresent();

    currentTime.set(TimeUnit.SECONDS.toNanos(customTtlSeconds + 1));
    assertThat(customCache.getByUserId("user-1")).isEmpty();
  }

  @Test
  void findsTheUserByEveryAliasAndOldAddressInAnyCase() {
    UserInfo user = sampleUser("user-1", "User@Example.com");
    putDefault(cache, user, List.of("Alias@example.com", "OLD@example.com"));

    assertThat(cache.getByEmail("user@example.com")).contains(user);
    assertThat(cache.getByEmail("USER@EXAMPLE.COM")).contains(user);
    assertThat(cache.getByEmail("alias@example.com")).contains(user);
    assertThat(cache.getByEmail("ALIAS@example.com")).contains(user);
    assertThat(cache.getByEmail("old@example.com")).contains(user);
    assertThat(cache.getByEmail("other@example.com")).isEmpty();
  }

  @Test
  void invalidateDropsAllTheAddressesOfTheEntry() {
    putDefault(cache, sampleUser("user-1", "user@example.com"), List.of("alias@example.com"));

    cache.invalidate("user-1");

    assertThat(cache.getByEmail("user@example.com")).isEmpty();
    assertThat(cache.getByEmail("alias@example.com")).isEmpty();
  }

  @Test
  void expiryDropsAllTheAddressesOfTheEntry() {
    putDefault(cache, sampleUser("user-1", "user@example.com"), List.of("alias@example.com"));

    currentTime.set(TimeUnit.SECONDS.toNanos(DEFAULT_TTL_SECONDS + 1));

    assertThat(cache.getByEmail("alias@example.com")).isEmpty();
    assertThat(cache.getByUserId("user-1")).isEmpty();
  }

  @Test
  void evictionDropsAllTheAddressesOfTheEntry() {
    UserInfoCache small =
        new UserInfoCache(
            TestCacheSettings.of(DEFAULT_TTL_SECONDS, 1, currentTime::get), currentTime::get);
    for (int i = 0; i < 10; i++) {
      putDefault(
          small,
          sampleUser("user-" + i, "user" + i + "@example.com"),
          List.of("alias" + i + "@example.com"));
    }

    for (int i = 0; i < 10; i++) {
      boolean byId = small.getByUserId("user-" + i).isPresent();
      assertThat(small.getByEmail("alias" + i + "@example.com").isPresent()).isEqualTo(byId);
      assertThat(small.getByEmail("user" + i + "@example.com").isPresent()).isEqualTo(byId);
    }
  }

  @Test
  void aliasMovedToAnotherUserSurvivesTheEvictionOfTheFirst() {
    putDefault(cache, sampleUser("user-1", "one@example.com"), List.of("shared@example.com"));
    putDefault(cache, sampleUser("user-2", "two@example.com"), List.of("shared@example.com"));

    cache.invalidate("user-1");

    assertThat(cache.getByEmail("shared@example.com"))
        .get()
        .extracting(UserInfo::userId)
        .isEqualTo("user-2");
  }

  @Test
  void aliasRemovedByAReputIsNoLongerFound() {
    putDefault(cache, sampleUser("user-1", "user@example.com"), List.of("alias@example.com"));
    putDefault(cache, sampleUser("user-1", "user@example.com"), List.of());

    assertThat(cache.getByEmail("alias@example.com")).isEmpty();
    assertThat(cache.getByEmail("user@example.com")).isPresent();
  }

  @Test
  void aliasStillHeldIsKeptByAReput() {
    putDefault(cache, sampleUser("user-1", "user@example.com"), List.of("alias@example.com"));
    putDefault(cache, sampleUser("user-1", "user@example.com"), List.of("alias@example.com"));

    assertThat(cache.getByEmail("alias@example.com")).isPresent();
  }
}
