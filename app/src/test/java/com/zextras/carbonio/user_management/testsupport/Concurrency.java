// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.testsupport;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

public final class Concurrency implements AfterEachCallback {

  private final List<Thread> started = new CopyOnWriteArrayList<>();
  private final ExecutorService threads =
      Executors.newCachedThreadPool(
          task -> {
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            started.add(thread);
            return thread;
          });

  @Override
  public void afterEach(ExtensionContext context) {
    threads.shutdownNow();
  }

  public <T> CompletableFuture<T> onThread(Supplier<T> task) {
    return CompletableFuture.supplyAsync(task, threads);
  }

  public CompletableFuture<Void> onThread(Runnable task) {
    return CompletableFuture.runAsync(task, threads);
  }

  public void awaitBlocked(int count) throws InterruptedException {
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

  public static void await(CountDownLatch latch) {
    try {
      latch.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
