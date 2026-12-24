// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import com.zextras.carbonio.user_management.record.UserMyself;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UserMyselfCacheTest {

  private AtomicLong currentTime;
  private UserMyselfCache cache;

  @BeforeEach
  void setUp() {
    currentTime = new AtomicLong(0);
    cache = cacheWith(900, 100_000);
  }

  private UserMyselfCache cacheWith(long ttlSeconds, long maxEntries) {
    Ticker ticker = currentTime::get;
    return new UserMyselfCache(
        TestCacheSettings.of(ttlSeconds, maxEntries, ticker),
        ticker,
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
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

  @Test
  void isCacheEnabled_returnsTrueWhenTtlPositive() {
    assertThat(cache.isCacheEnabled()).isTrue();
  }

  @Test
  void isCacheEnabled_returnsFalseWhenTtlZero() {
    assertThat(cacheWith(0, 100_000).isCacheEnabled()).isFalse();
  }

  @Test
  void isCacheEnabled_returnsFalseWhenTtlNegative() {
    assertThat(cacheWith(-5, 100_000).isCacheEnabled()).isFalse();
  }

  @Test
  void defaultTtlIsFifteenMinutesWhenTheTokenLastsLonger() {
    long twoDaysMs = TimeUnit.DAYS.toMillis(2);
    cache.put("token-abc", "user-1", sampleMyself(), twoDaysMs);

    currentTime.set(TimeUnit.SECONDS.toNanos(899));
    assertThat(cache.getByToken("token-abc")).isPresent();

    currentTime.set(TimeUnit.SECONDS.toNanos(901));
    assertThat(cache.getByToken("token-abc")).isEmpty();
  }

  @Test
  void aLongConfiguredTtlIsStillCappedByTheToken() {
    UserMyselfCache configCache = cacheWith(43200, 100_000);

    configCache.put("token-abc", "user-1", sampleMyself(), TimeUnit.HOURS.toMillis(1));

    currentTime.set(TimeUnit.MINUTES.toNanos(59));
    assertThat(configCache.getByToken("token-abc")).isPresent();
    currentTime.set(TimeUnit.MINUTES.toNanos(61));
    assertThat(configCache.getByToken("token-abc")).isEmpty();
  }

  @Test
  void holdsAtMostTheConfiguredNumberOfEntries() {
    UserMyselfCache small = cacheWith(900, 2);
    for (int i = 0; i < 10; i++) {
      small.put("token-" + i, "user-" + i, sampleMyself(), 30_000L);
    }

    long held = 0;
    for (int i = 0; i < 10; i++) {
      boolean cached = small.getByToken("token-" + i).isPresent();
      assertThat(small.resolveUserId("token-" + i).isPresent()).isEqualTo(cached);
      held += cached ? 1 : 0;
    }
    assertThat(held).isLessThanOrEqualTo(2);
  }

  @Test
  void putAndGetByToken() {
    cache.put("token-abc", "user-1", sampleMyself(), 30_000L);

    assertThat(cache.getByToken("token-abc")).contains(sampleMyself());
  }

  @Test
  void resolveUserId() {
    cache.put("token-abc", "user-1", sampleMyself(), 30_000L);

    assertThat(cache.resolveUserId("token-abc")).contains("user-1");
  }

  @Test
  void resolveUserIdReturnsEmptyWhenUnknown() {
    assertThat(cache.resolveUserId("unknown-token")).isEmpty();
  }

  @Test
  void getByTokenReturnsEmptyWhenUnknown() {
    assertThat(cache.getByToken("unknown-token")).isEmpty();
  }

  @Test
  void ttlUsesMinOfConfigAndRemaining() {
    // Config = 5 seconds, remaining = 30 seconds -> should use 5s
    UserMyselfCache configCache = cacheWith(5, 100_000);

    configCache.put("token-abc", "user-1", sampleMyself(), 30_000L);

    currentTime.set(TimeUnit.SECONDS.toNanos(6));
    assertThat(configCache.getByToken("token-abc")).isEmpty();
  }

  @Test
  void ttlUsesRemainingWhenSmallerThanConfig() {
    // Config = 60 seconds, remaining = 5 seconds -> should use 5s
    UserMyselfCache configCache = cacheWith(60, 100_000);

    configCache.put("token-abc", "user-1", sampleMyself(), 5_000L);

    currentTime.set(TimeUnit.SECONDS.toNanos(6));
    assertThat(configCache.getByToken("token-abc")).isEmpty();
  }

  @Test
  void entryAvailableBeforeExpiryAndGoneAfter() {
    cache.put("token-abc", "user-1", sampleMyself(), 500L);

    // 400ms -> still in cache
    currentTime.set(TimeUnit.MILLISECONDS.toNanos(400));
    assertThat(cache.getByToken("token-abc")).contains(sampleMyself());

    // 1s -> expired
    currentTime.set(TimeUnit.MILLISECONDS.toNanos(1000));
    assertThat(cache.getByToken("token-abc")).isEmpty();
  }

  @Test
  void invalidateByTokenRemovesEntry() {
    cache.put("token-abc", "user-1", sampleMyself(), 30_000L);

    cache.invalidateByToken("token-abc");

    assertThat(cache.getByToken("token-abc")).isEmpty();
  }

  @Test
  void oneTokenPerUser_newTokenInvalidatesOldToken() {
    long expiresAt = 30_000L;
    cache.put("token-A", "user-1", sampleMyself(), expiresAt);
    cache.put("token-B", "user-1", sampleMyself(), expiresAt);

    // Old token should be invalidated
    assertThat(cache.getByToken("token-A")).isEmpty();
    // New token should be present
    assertThat(cache.getByToken("token-B")).contains(sampleMyself());
    assertThat(cache.resolveUserId("token-B")).contains("user-1");
  }

  @Test
  void oneTokenPerUser_sameTokenReplaceIsSafe() {
    long expiresAt = 30_000L;
    cache.put("token-A", "user-1", sampleMyself(), expiresAt);
    // Re-put the same token (e.g., refresh from L1)
    cache.put("token-A", "user-1", sampleMyself(), expiresAt);

    assertThat(cache.getByToken("token-A")).contains(sampleMyself());
    assertThat(cache.resolveUserId("token-A")).contains("user-1");
  }

  @Test
  void indexesSurviveAReputOfTheSameTokenAfterExpiry() {
    cache.put("token-A", "user-1", sampleMyself(), 500L);
    currentTime.set(TimeUnit.MILLISECONDS.toNanos(1000));
    assertThat(cache.getByToken("token-A")).isEmpty();

    cache.put("token-A", "user-1", sampleMyself(), 30_000L);
    ForkJoinPool.commonPool().awaitQuiescence(5, TimeUnit.SECONDS);
    cache.put("token-B", "user-1", sampleMyself(), 30_000L);

    assertThat(cache.resolveUserId("token-B")).contains("user-1");
    assertThat(cache.getByToken("token-A")).isEmpty();
  }

  @Test
  void differentUsersHaveIndependentTokens() {
    long expiresAt = 30_000L;
    UserMyself myself1 = sampleMyself();
    UserMyself myself2 =
        new UserMyself(
            "user-2",
            "other@example.com",
            "Jane Doe",
            "example.com",
            "ACTIVE",
            "INTERNAL",
            "cos-2",
            "dom-2",
            false,
            "it",
            List.of(),
            Map.of());

    cache.put("token-A", "user-1", myself1, expiresAt);
    cache.put("token-B", "user-2", myself2, expiresAt);

    assertThat(cache.getByToken("token-A")).contains(myself1);
    assertThat(cache.getByToken("token-B")).contains(myself2);
  }

  @Test
  void theCalendarResourceFlagLivesAndDiesWithTheEntry() {
    cache.put("token-abc", "user-1", sampleMyself(), 30_000L, true);
    assertThat(cache.isCalendarResource("token-abc")).isTrue();

    cache.invalidateByToken("token-abc");
    assertThat(cache.isCalendarResource("token-abc")).isFalse();

    cache.put("token-abc", "user-1", sampleMyself(), 30_000L, true);
    cache.put("token-abc", "user-1", sampleMyself(), 30_000L);
    assertThat(cache.isCalendarResource("token-abc")).isFalse();
  }
}
