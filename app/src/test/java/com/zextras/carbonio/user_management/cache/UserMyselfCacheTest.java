// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import com.zextras.carbonio.user_management.record.UserMyself;
import com.zextras.carbonio.user_management.testsupport.FakeTime;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class UserMyselfCacheTest {

  private final FakeTime time = new FakeTime();
  private UserMyselfCache cache;

  @BeforeEach
  void setUp() {
    cache = cacheWith(900, 100_000);
  }

  private UserMyselfCache cacheWith(long ttlSeconds, long maxEntries) {
    Ticker ticker = time.ticker();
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

  @ParameterizedTest
  @CsvSource({
    "900, 172800000, 900000",
    "43200, 3600000, 3600000",
    "5, 30000, 5000",
    "60, 5000, 5000",
    "900, 500, 500"
  })
  void theTtlIsTheSmallestOfTheConfiguredTtlAndTheTokenRemainingLifetime(
      long configTtlSeconds, long remainingMillis, long expectedMillis) {
    UserMyselfCache configCache = cacheWith(configTtlSeconds, 100_000);
    configCache.put("token-abc", "user-1", sampleMyself(), remainingMillis);

    time.setNanos(TimeUnit.MILLISECONDS.toNanos(expectedMillis - 1));
    assertThat(configCache.getByToken("token-abc")).contains(sampleMyself());

    time.setNanos(TimeUnit.MILLISECONDS.toNanos(expectedMillis));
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
      held += small.getByToken("token-" + i).isPresent() ? 1 : 0;
    }
    assertThat(held).isLessThanOrEqualTo(2);
  }

  @Test
  void oneTokenPerUser_newTokenInvalidatesOldToken() {
    UserMyself other = sampleMyself();
    cache.put("token-other", "user-2", other, 30_000L);
    cache.put("token-A", "user-1", sampleMyself(), 30_000L);
    cache.put("token-A", "user-1", sampleMyself(), 30_000L);
    assertThat(cache.getByToken("token-A")).contains(sampleMyself());

    cache.put("token-B", "user-1", sampleMyself(), 30_000L);

    assertThat(cache.getByToken("token-A")).isEmpty();
    assertThat(cache.getByToken("token-B")).contains(sampleMyself());
    assertThat(cache.getByToken("token-other")).contains(other);
    assertThat(cache.getByToken("unknown-token")).isEmpty();
  }

  @Test
  void indexesSurviveAReputOfTheSameTokenAfterExpiry() {
    cache.put("token-A", "user-1", sampleMyself(), 500L);
    time.setNanos(TimeUnit.MILLISECONDS.toNanos(1000));
    assertThat(cache.getByToken("token-A")).isEmpty();

    cache.put("token-A", "user-1", sampleMyself(), 30_000L);
    ForkJoinPool.commonPool().awaitQuiescence(5, TimeUnit.SECONDS);
    cache.put("token-B", "user-1", sampleMyself(), 30_000L);

    assertThat(cache.getByToken("token-B")).contains(sampleMyself());
    assertThat(cache.getByToken("token-A")).isEmpty();
  }

  @Test
  void theCalendarResourceFlagLivesAndDiesWithTheEntry() {
    cache.put("token-abc", "user-1", sampleMyself(), 30_000L, true);
    assertThat(cache.isCalendarResource("token-abc")).isTrue();

    cache.invalidateByToken("token-abc");
    assertThat(cache.isCalendarResource("token-abc")).isFalse();
    assertThat(cache.getByToken("token-abc")).isEmpty();

    cache.put("token-abc", "user-1", sampleMyself(), 30_000L, true);
    cache.put("token-abc", "user-1", sampleMyself(), 30_000L);
    assertThat(cache.isCalendarResource("token-abc")).isFalse();
  }
}
