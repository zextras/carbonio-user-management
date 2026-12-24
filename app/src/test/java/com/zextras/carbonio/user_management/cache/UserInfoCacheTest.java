// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import com.zextras.carbonio.user_management.record.UserInfo;
import com.zextras.carbonio.user_management.testsupport.FakeTime;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class UserInfoCacheTest {

  private static final long DEFAULT_TTL_SECONDS = 900;

  private final FakeTime time = new FakeTime();
  private UserInfoCache cache;

  @BeforeEach
  void setUp() {
    Ticker ticker = time.ticker();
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
  void findsTheUserByEveryAliasAndOldAddressInAnyCase() {
    UserInfo user = sampleUser("user-1", "User@Example.com");
    putDefault(cache, user, List.of("Alias@example.com", "OLD@example.com"));

    assertThat(cache.getByUserId("user-1")).contains(user);
    assertThat(cache.getByEmail("user@example.com")).contains(user);
    assertThat(cache.getByEmail("USER@EXAMPLE.COM")).contains(user);
    assertThat(cache.getByEmail("alias@example.com")).contains(user);
    assertThat(cache.getByEmail("ALIAS@example.com")).contains(user);
    assertThat(cache.getByEmail("old@example.com")).contains(user);
    assertThat(cache.getByUserId("other")).isEmpty();
    assertThat(cache.getByEmail("other@example.com")).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(longs = {100, 21600})
  void anEntryAndAllItsAddressesLiveForThePutTtl(long putTtlSeconds) {
    UserInfo user = sampleUser("user-1", "user@example.com");
    cache.put(user, List.of("alias@example.com"), Duration.ofSeconds(putTtlSeconds));

    time.setNanos(TimeUnit.SECONDS.toNanos(putTtlSeconds - 1));
    assertThat(cache.getByUserId("user-1")).contains(user);
    assertThat(cache.getByEmail("user@example.com")).contains(user);
    assertThat(cache.getByEmail("alias@example.com")).contains(user);

    time.setNanos(TimeUnit.SECONDS.toNanos(putTtlSeconds + 1));
    assertThat(cache.getByUserId("user-1")).isEmpty();
    assertThat(cache.getByEmail("user@example.com")).isEmpty();
    assertThat(cache.getByEmail("alias@example.com")).isEmpty();
  }

  @Test
  void aReputDropsTheAddressesTheUserNoLongerHolds() {
    putDefault(
        cache,
        sampleUser("user-1", "old@example.com"),
        List.of("dropped@example.com", "kept@example.com"));
    UserInfo reput = sampleUser("user-1", "new@example.com");
    putDefault(cache, reput, List.of("kept@example.com"));

    assertThat(cache.getByEmail("old@example.com")).isEmpty();
    assertThat(cache.getByEmail("dropped@example.com")).isEmpty();
    assertThat(cache.getByEmail("kept@example.com")).contains(reput);
    assertThat(cache.getByEmail("new@example.com")).contains(reput);
  }

  @Test
  void evictionDropsAllTheAddressesOfTheEntry() {
    UserInfoCache small =
        new UserInfoCache(
            TestCacheSettings.of(DEFAULT_TTL_SECONDS, 2, time.ticker()), time.ticker());
    for (int i = 0; i < 10; i++) {
      putDefault(
          small,
          sampleUser("user-" + i, "user" + i + "@example.com"),
          List.of("alias" + i + "@example.com"));
    }

    long held = 0;
    for (int i = 0; i < 10; i++) {
      boolean byId = small.getByUserId("user-" + i).isPresent();
      assertThat(small.getByEmail("alias" + i + "@example.com").isPresent()).isEqualTo(byId);
      assertThat(small.getByEmail("user" + i + "@example.com").isPresent()).isEqualTo(byId);
      held += byId ? 1 : 0;
    }
    assertThat(held).isLessThanOrEqualTo(2);
  }

  @Test
  void emailIndexSurvivesAReputAfterExpiry() {
    UserInfo user = sampleUser("user-1", "user@example.com");
    putDefault(cache, user);
    time.setNanos(TimeUnit.SECONDS.toNanos(DEFAULT_TTL_SECONDS + 1));
    assertThat(cache.getByUserId("user-1")).isEmpty();

    putDefault(cache, user);
    ForkJoinPool.commonPool().awaitQuiescence(5, TimeUnit.SECONDS);

    assertThat(cache.getByEmail("user@example.com")).contains(user);
  }

  @Test
  void aliasMovedToAnotherUserSurvivesTheEvictionOfTheFirst() {
    cache.put(
        sampleUser("user-1", "one@example.com"),
        List.of("shared@example.com"),
        Duration.ofSeconds(100));
    putDefault(cache, sampleUser("user-2", "two@example.com"), List.of("shared@example.com"));

    time.setNanos(TimeUnit.SECONDS.toNanos(101));
    assertThat(cache.getByUserId("user-1")).isEmpty();
    ForkJoinPool.commonPool().awaitQuiescence(5, TimeUnit.SECONDS);

    assertThat(cache.getByEmail("shared@example.com"))
        .get()
        .extracting(UserInfo::userId)
        .isEqualTo("user-2");
  }
}
