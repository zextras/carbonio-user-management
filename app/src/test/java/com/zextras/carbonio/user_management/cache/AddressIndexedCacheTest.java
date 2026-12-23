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
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AddressIndexedCacheTest {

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

  private record Account(String name, List<String> addresses) {}

  private final AtomicLong now = new AtomicLong();

  private AddressIndexedCache<Account> cache(long maxEntries) {
    return new AddressIndexedCache<>(
        TestCacheSettings.of(100, maxEntries, now::get), now::get, Account::addresses);
  }

  @Test
  void findsAnEntryByIdAndByEveryAddressIgnoringCase() {
    AddressIndexedCache<Account> cache = cache(10);
    Account account = new Account("a", List.of("A@x.com", "alias@x.com"));
    cache.put("id-1", account);

    assertThat(cache.getById("id-1")).contains(account);
    assertThat(cache.getByAddress("a@X.com")).contains(account);
    assertThat(cache.getByAddress("ALIAS@x.com")).contains(account);
    assertThat(cache.getByAddress("other@x.com")).isEmpty();
    assertThat(cache.indexSize()).isEqualTo(2);
  }

  @Test
  void aLoadedEntryIsIndexedAndALoaderReturningNullCachesNothing() {
    AddressIndexedCache<Account> cache = cache(10);

    Account loaded = cache.get("id-1", id -> new Account("a", List.of("a@x.com")));

    assertThat(cache.getByAddress("a@x.com")).contains(loaded);
    assertThat(cache.get("id-2", id -> null)).isNull();
    assertThat(cache.getById("id-2")).isEmpty();
    assertThat(cache.indexSize()).isEqualTo(1);
  }

  @Test
  void anExpiredEntryAndItsAddressesAreGone() {
    AddressIndexedCache<Account> cache = cache(10);
    cache.put("id-1", new Account("a", List.of("a@x.com")));

    now.set(TimeUnit.SECONDS.toNanos(101));

    assertThat(cache.getById("id-1")).isEmpty();
    assertThat(cache.getByAddress("a@x.com")).isEmpty();
    assertThat(cache.indexSize()).isZero();
  }

  @Test
  void aReplacementDropsTheAddressesItNoLongerHolds() {
    AddressIndexedCache<Account> cache = cache(10);
    cache.put("id-1", new Account("a", List.of("a@x.com", "old@x.com")));
    Account replacement = new Account("a", List.of("a@x.com", "new@x.com"));

    cache.put("id-1", replacement);

    assertThat(cache.getByAddress("old@x.com")).isEmpty();
    assertThat(cache.getByAddress("a@x.com")).contains(replacement);
    assertThat(cache.getByAddress("new@x.com")).contains(replacement);
    assertThat(cache.indexSize()).isEqualTo(2);
  }

  @Test
  void anAddressMovedToAnotherEntryFollowsTheNewOwnerWhenTheOldOneIsInvalidated() {
    AddressIndexedCache<Account> cache = cache(10);
    cache.put("id-1", new Account("a", List.of("shared@x.com")));
    Account second = new Account("b", List.of("shared@x.com"));
    cache.put("id-2", second);

    cache.invalidate("id-1");

    assertThat(cache.getByAddress("shared@x.com")).contains(second);
  }

  @Test
  void aFullCacheEvictsAndForgetsTheAddressesOfTheEvictedEntries() {
    AddressIndexedCache<Account> cache = cache(2);
    for (int i = 0; i < 50; i++) {
      cache.put("id-" + i, new Account("a" + i, List.of("a" + i + "@x.com")));
    }

    long present = 0;
    for (int i = 0; i < 50; i++) {
      boolean byId = cache.getById("id-" + i).isPresent();
      boolean byAddress = cache.getByAddress("a" + i + "@x.com").isPresent();
      assertThat(byAddress).isEqualTo(byId);
      present += byId ? 1 : 0;
    }
    assertThat(present).isLessThanOrEqualTo(2);
    assertThat(cache.indexSize()).isEqualTo((int) present);
  }

  @Test
  void aSlowLoadDoesNotBlockAnotherIdInTheSameHashBin() throws Exception {
    assertThat("Aa".hashCode()).isEqualTo("BB".hashCode());
    AddressIndexedCache<Account> cache = cache(10);
    CountDownLatch slowStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    try {
      onThread(
          () ->
              cache.get(
                  "Aa",
                  k -> {
                    slowStarted.countDown();
                    TtlCacheTest.await(release);
                    return new Account("slow", List.of("slow@x.com"));
                  }));
      assertThat(slowStarted.await(5, TimeUnit.SECONDS)).isTrue();

      CompletableFuture<Account> other =
          onThread(() -> cache.get("BB", k -> new Account("fast", List.of("fast@x.com"))));

      assertThat(other.get(2, TimeUnit.SECONDS).name()).isEqualTo("fast");
    } finally {
      release.countDown();
    }
  }

  @Test
  void concurrentMissesOnTheSameIdRunTheLoaderOnceAndIndexItOnce() throws Exception {
    AddressIndexedCache<Account> cache = cache(10);
    AtomicInteger calls = new AtomicInteger();
    CountDownLatch release = new CountDownLatch(1);
    List<CompletableFuture<Account>> results = new ArrayList<>();
    for (int i = 0; i < 16; i++) {
      results.add(
          onThread(
              () ->
                  cache.get(
                      "id-1",
                      k -> {
                        calls.incrementAndGet();
                        TtlCacheTest.await(release);
                        return new Account("a", List.of("a@x.com", "b@x.com"));
                      })));
    }
    awaitBlocked(16);
    release.countDown();

    Account first = results.get(0).get(5, TimeUnit.SECONDS);
    for (CompletableFuture<Account> result : results) {
      assertThat(result.get(5, TimeUnit.SECONDS)).isSameAs(first);
    }
    assertThat(calls).hasValue(1);
    assertThat(cache.indexSize()).isEqualTo(2);
  }

  @Test
  void aLoaderFailureReachesEveryWaiterAndTheNextCallLoadsAgain() throws Exception {
    AddressIndexedCache<Account> cache = cache(10);
    AtomicInteger calls = new AtomicInteger();
    CountDownLatch release = new CountDownLatch(1);
    List<CompletableFuture<Account>> results = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      results.add(
          onThread(
              () ->
                  cache.get(
                      "id-1",
                      k -> {
                        calls.incrementAndGet();
                        TtlCacheTest.await(release);
                        throw new DirectoryException("boom", null);
                      })));
    }
    awaitBlocked(8);
    release.countDown();

    for (CompletableFuture<Account> result : results) {
      assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS))
          .hasRootCauseInstanceOf(DirectoryException.class)
          .hasRootCauseMessage("boom");
    }
    assertThat(calls).hasValue(1);
    assertThat(cache.getById("id-1")).isEmpty();
    assertThat(cache.indexSize()).isZero();
    assertThat(cache.get("id-1", k -> new Account("a", List.of("a@x.com")))).isNotNull();
    assertThat(cache.getByAddress("a@x.com")).isPresent();
  }

  @Test
  void aWaiterWhoseLeaderNeverFinishesFailsWithinTheBudgetWithoutLoading() throws Exception {
    AddressIndexedCache<Account> cache =
        new AddressIndexedCache<>(
            TestCacheSettings.of(100, 10, now::get),
            now::get,
            Account::addresses,
            Duration.ofMillis(300));
    CountDownLatch leaderStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger waiterLoads = new AtomicInteger();
    try {
      onThread(
          () ->
              cache.get(
                  "id-1",
                  k -> {
                    leaderStarted.countDown();
                    TtlCacheTest.await(release);
                    return new Account("a", List.of("a@x.com"));
                  }));
      assertThat(leaderStarted.await(5, TimeUnit.SECONDS)).isTrue();

      long start = System.nanoTime();
      assertThatThrownBy(
              () ->
                  cache.get(
                      "id-1",
                      k -> {
                        waiterLoads.incrementAndGet();
                        return new Account("x", List.of("x@x.com"));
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
  void anEntryLoadedThroughGetExpiresAfterTheTtlAndTakesItsAddressesAway() {
    AddressIndexedCache<Account> cache = cache(10);
    cache.get("id-1", k -> new Account("a", List.of("a@x.com")));

    now.set(TimeUnit.SECONDS.toNanos(99));
    assertThat(cache.getByAddress("a@x.com")).isPresent();
    now.set(TimeUnit.SECONDS.toNanos(101));
    assertThat(cache.getById("id-1")).isEmpty();
    assertThat(cache.indexSize()).isZero();
  }

  @Test
  void aPutDuringALoadWinsOverTheLoadedValue() throws Exception {
    AddressIndexedCache<Account> cache = cache(10);
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<Account> load =
        onThread(
            () ->
                cache.get(
                    "id-1",
                    k -> {
                      started.countDown();
                      TtlCacheTest.await(release);
                      return new Account("old", List.of("old@x.com"));
                    }));
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
    Account fresh = new Account("fresh", List.of("fresh@x.com"));

    cache.put("id-1", fresh);
    release.countDown();
    load.get(5, TimeUnit.SECONDS);

    assertThat(cache.getById("id-1")).contains(fresh);
    assertThat(cache.getByAddress("old@x.com")).isEmpty();
    assertThat(cache.indexSize()).isEqualTo(1);
  }

  @Test
  void concurrentPutsLoadsAndInvalidationsLeaveNoOrphanIndexKeys() throws Exception {
    int threads = 8;
    int keys = 2;
    ExecutorService executor = Executors.newFixedThreadPool(threads);
    try {
      for (int round = 0; round < 3_000; round++) {
        AddressIndexedCache<Account> cache = cache(1000);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> tasks = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
          Random random = new Random(round * 31L + t);
          tasks.add(
              executor.submit(
                  () -> {
                    start.await();
                    for (int i = 0; i < 6; i++) {
                      String id = "id-" + random.nextInt(keys);
                      switch (random.nextInt(3)) {
                        case 0 -> cache.put(id, accountFor(id, random.nextInt(3)));
                        case 1 -> cache.invalidate(id);
                        default -> cache.get(id, k -> accountFor(k, random.nextInt(3)));
                      }
                    }
                    return null;
                  }));
        }
        start.countDown();
        for (Future<?> task : tasks) {
          task.get(60, TimeUnit.SECONDS);
        }
        assertIndexMatchesTheEntries(cache, keys);
      }
    } finally {
      executor.shutdownNow();
    }
  }

  private static void assertIndexMatchesTheEntries(AddressIndexedCache<Account> cache, int keys) {
    int expected = 0;
    for (int k = 0; k < keys; k++) {
      Optional<Account> held = cache.getById("id-" + k);
      if (held.isPresent()) {
        expected += held.get().addresses().size();
        for (String address : held.get().addresses()) {
          assertThat(cache.getByAddress(address)).isEqualTo(held);
        }
      }
    }
    assertThat(cache.indexSize()).isEqualTo(expected);
  }

  private static Account accountFor(String id, int variant) {
    List<String> addresses = new ArrayList<>();
    for (int i = 0; i <= variant; i++) {
      addresses.add(id + "-" + i + "@x.com");
    }
    return new Account(id, addresses);
  }
}
