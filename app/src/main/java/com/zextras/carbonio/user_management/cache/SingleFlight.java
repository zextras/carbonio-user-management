// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import com.zextras.carbonio.user_management.ldap.DirectoryException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

final class SingleFlight<K, V> {

  private final ConcurrentHashMap<K, CompletableFuture<V>> inflight = new ConcurrentHashMap<>();
  private final long waitBudgetMillis;

  SingleFlight(Duration waitBudget) {
    this.waitBudgetMillis = waitBudget.toMillis();
  }

  V run(K key, Supplier<V> cached, Function<K, V> loader, UnaryOperator<V> store) {
    CompletableFuture<V> future = new CompletableFuture<>();
    CompletableFuture<V> leader = inflight.putIfAbsent(key, future);
    if (leader != null) {
      return await(leader);
    }
    try {
      V result = cached.get();
      if (result == null) {
        // load outside the compute lock
        result = loader.apply(key);
        if (result != null && inflight.get(key) == future) {
          result = store.apply(result);
        }
      }
      future.complete(result);
      return result;
    } catch (Throwable e) {
      future.completeExceptionally(e);
      throw e;
    } finally {
      inflight.remove(key, future);
    }
  }

  void forget(K key) {
    inflight.remove(key);
  }

  private V await(CompletableFuture<V> leader) {
    try {
      return leader.get(waitBudgetMillis, TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      throw new DirectoryException("Timed out waiting for the in-flight load", e);
    } catch (ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof RuntimeException re) {
        throw re;
      }
      if (cause instanceof Error err) {
        throw err;
      }
      throw new DirectoryException("In-flight load failed", cause);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new DirectoryException("Interrupted waiting for the in-flight load", e);
    }
  }
}
