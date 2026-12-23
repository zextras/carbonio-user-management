// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zextras.carbonio.user_management.ldap.DirectoryException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TtlCacheTest {

  private final List<Thread> started = new CopyOnWriteArrayList<>();
  private final ExecutorService threads =
      Executors.newCachedThreadPool(
          task -> {
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            started.add(thread);
            return thread;
          });

  @AfterEach
  void stopThreads() {
    threads.shutdownNow();
  }

  private <T> CompletableFuture<T> onThread(Supplier<T> task) {
    return CompletableFuture.supplyAsync(task, threads);
  }

  private CompletableFuture<Void> onThread(Runnable task) {
    return CompletableFuture.runAsync(task, threads);
  }

  private void awaitBlocked(int count) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (started.stream()
            .map(Thread::getState)
            .filter(s -> s == Thread.State.WAITING || s == Thread.State.TIMED_WAITING)
            .count()
        < count) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("the threads did not block in time");
      }
      Thread.sleep(10);
    }
  }

  private final AtomicLong now = new AtomicLong();

  private TtlCache<String, String> cache() {
    return new TtlCache<>(TestCacheSettings.of(100, 1000, now::get), now::get);
  }

  @Test
  void aSlowLoadDoesNotBlockAnotherKeyInTheSameHashBin() throws Exception {
    assertThat("Aa".hashCode()).isEqualTo("BB".hashCode());
    TtlCache<String, String> cache = cache();
    CountDownLatch slowStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    try {
      onThread(
          () ->
              cache.get(
                  "Aa",
                  k -> {
                    slowStarted.countDown();
                    await(release);
                    return "slow";
                  }));
      assertThat(slowStarted.await(5, TimeUnit.SECONDS)).isTrue();

      CompletableFuture<String> other = onThread(() -> cache.get("BB", k -> "fast"));

      assertThat(other.get(2, TimeUnit.SECONDS)).isEqualTo("fast");
    } finally {
      release.countDown();
    }
  }

  @Test
  void concurrentMissesOnTheSameKeyRunTheLoaderOnce() throws Exception {
    TtlCache<String, String> cache = cache();
    AtomicInteger calls = new AtomicInteger();
    CountDownLatch release = new CountDownLatch(1);
    int threads = 16;
    List<CompletableFuture<String>> results = new ArrayList<>();
    for (int i = 0; i < threads; i++) {
      results.add(
          onThread(
              () ->
                  cache.get(
                      "k",
                      k -> {
                        calls.incrementAndGet();
                        await(release);
                        return "v";
                      })));
    }
    awaitBlocked(threads);
    release.countDown();

    for (CompletableFuture<String> result : results) {
      assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("v");
    }
    assertThat(calls).hasValue(1);
  }

  @Test
  void aLoaderFailureReachesEveryWaiterAndTheNextCallLoadsAgain() throws Exception {
    TtlCache<String, String> cache = cache();
    AtomicInteger calls = new AtomicInteger();
    CountDownLatch release = new CountDownLatch(1);
    List<CompletableFuture<String>> results = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      results.add(
          onThread(
              () ->
                  cache.get(
                      "k",
                      k -> {
                        calls.incrementAndGet();
                        await(release);
                        throw new DirectoryException("boom", null);
                      })));
    }
    awaitBlocked(8);
    release.countDown();

    for (CompletableFuture<String> result : results) {
      assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS))
          .hasRootCauseInstanceOf(DirectoryException.class)
          .hasRootCauseMessage("boom");
    }
    assertThat(calls).hasValue(1);
    assertThat(cache.getIfPresent("k")).isNull();
    assertThat(cache.get("k", k -> "ok")).isEqualTo("ok");
  }

  @Test
  void aWaiterWhoseLeaderNeverFinishesFailsWithinTheBudgetWithoutLoading() throws Exception {
    TtlCache<String, String> cache =
        new TtlCache<>(TestCacheSettings.of(100, 1000, now::get), now::get, Duration.ofMillis(300));
    CountDownLatch leaderStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger waiterLoads = new AtomicInteger();
    try {
      onThread(
          () ->
              cache.get(
                  "k",
                  k -> {
                    leaderStarted.countDown();
                    await(release);
                    return "v";
                  }));
      assertThat(leaderStarted.await(5, TimeUnit.SECONDS)).isTrue();

      long start = System.nanoTime();
      assertThatThrownBy(
              () ->
                  cache.get(
                      "k",
                      k -> {
                        waiterLoads.incrementAndGet();
                        return "x";
                      }))
          .isInstanceOf(DirectoryException.class);
      long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

      assertThat(elapsedMillis).isBetween(250L, 1500L);
      assertThat(waiterLoads).hasValue(0);
    } finally {
      release.countDown();
    }
  }

  @Test
  void nullLoadsAreNotCachedButEmptyOptionalsAre() {
    TtlCache<String, Optional<String>> cache =
        new TtlCache<>(TestCacheSettings.of(100, 1000, now::get), now::get);
    AtomicInteger calls = new AtomicInteger();

    cache.get(
        "n",
        k -> {
          calls.incrementAndGet();
          return null;
        });
    cache.get(
        "n",
        k -> {
          calls.incrementAndGet();
          return null;
        });
    cache.get(
        "e",
        k -> {
          calls.incrementAndGet();
          return Optional.empty();
        });
    cache.get(
        "e",
        k -> {
          calls.incrementAndGet();
          return Optional.empty();
        });

    assertThat(calls).hasValue(3);
  }

  @Test
  void anEntryExpiresAfterTheTtlFromItsLoad() {
    TtlCache<String, String> cache = cache();
    cache.get("k", k -> "v1");

    now.set(TimeUnit.SECONDS.toNanos(99));
    assertThat(cache.get("k", k -> "v2")).isEqualTo("v1");
    now.set(TimeUnit.SECONDS.toNanos(101));
    assertThat(cache.get("k", k -> "v2")).isEqualTo("v2");
  }

  @Test
  void aNonPositiveTtlLoadsEveryTimeAndCachesNothing() {
    TtlCache<String, String> cache =
        new TtlCache<>(TestCacheSettings.of(0, 1000, now::get), now::get);
    AtomicInteger calls = new AtomicInteger();

    cache.get("k", k -> "v" + calls.incrementAndGet());
    cache.get("k", k -> "v" + calls.incrementAndGet());

    assertThat(calls).hasValue(2);
    assertThat(cache.getIfPresent("k")).isNull();
  }

  @Test
  void theCacheHoldsAtMostMaxEntries() {
    TtlCache<String, String> cache =
        new TtlCache<>(TestCacheSettings.of(100, 2, now::get), now::get);
    for (int i = 0; i < 50; i++) {
      cache.get("k" + i, k -> "v");
    }

    long present = 0;
    for (int i = 0; i < 50; i++) {
      present += cache.getIfPresent("k" + i) != null ? 1 : 0;
    }
    assertThat(present).isLessThanOrEqualTo(2);
  }

  @Test
  void anInvalidationDuringALoadStopsItsResultFromBeingCached() throws Exception {
    TtlCache<String, String> cache = cache();
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<String> load =
        onThread(
            () ->
                cache.get(
                    "k",
                    k -> {
                      started.countDown();
                      await(release);
                      return "stale";
                    }));
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

    cache.invalidate("k");
    release.countDown();

    assertThat(load.get(5, TimeUnit.SECONDS)).isEqualTo("stale");
    assertThat(cache.getIfPresent("k")).isNull();
  }

  static void await(CountDownLatch latch) {
    try {
      latch.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
