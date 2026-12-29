// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

@Startup
@ApplicationScoped
public class UserManagementMetrics {

  public static final String MAILBOX_CALLS = "carbonio.user.management.mailbox.calls";
  public static final String CACHE_LOOKUPS = "carbonio.user.management.cache.lookups";

  public enum Operation {
    MYSELF,
    ID,
    EMAIL,
    BATCH
  }

  public enum Outcome {
    SUCCESS,
    REJECTED,
    IO_ERROR,
    TIMEOUT
  }

  public enum CacheResult {
    HIT,
    MISS,
    BYPASS
  }

  private static final Duration[] BUCKETS = {
    Duration.ofMillis(10),
    Duration.ofMillis(50),
    Duration.ofMillis(100),
    Duration.ofMillis(250),
    Duration.ofMillis(500),
    Duration.ofSeconds(1),
    Duration.ofSeconds(5),
    Duration.ofSeconds(30)
  };

  private final Map<Operation, Map<Outcome, Timer>> mailboxCalls = new EnumMap<>(Operation.class);
  private final Map<Operation, Map<CacheResult, Counter>> cacheLookups =
      new EnumMap<>(Operation.class);

  @Inject
  public UserManagementMetrics(MeterRegistry registry) {
    for (Operation operation : Operation.values()) {
      Map<Outcome, Timer> timers = new EnumMap<>(Outcome.class);
      for (Outcome outcome : Outcome.values()) {
        timers.put(
            outcome,
            Timer.builder(MAILBOX_CALLS)
                .description("Calls to the mailbox internal API, by operation and outcome")
                .tag("operation", label(operation))
                .tag("outcome", label(outcome))
                .serviceLevelObjectives(BUCKETS)
                .register(registry));
      }
      mailboxCalls.put(operation, timers);

      Map<CacheResult, Counter> counters = new EnumMap<>(CacheResult.class);
      for (CacheResult result : CacheResult.values()) {
        if (result == CacheResult.BYPASS && operation != Operation.MYSELF) {
          continue;
        }
        counters.put(
            result,
            Counter.builder(CACHE_LOOKUPS)
                .description("Lookups answered from the in-process cache or sent to mailbox")
                .tag("operation", label(operation))
                .tag("result", label(result))
                .register(registry));
      }
      cacheLookups.put(operation, counters);
    }
  }

  public void recordMailboxCall(Operation operation, Outcome outcome, Duration elapsed) {
    mailboxCalls.get(operation).get(outcome).record(elapsed);
  }

  public void recordCacheLookup(Operation operation, CacheResult result) {
    Counter counter = cacheLookups.get(operation).get(result);
    if (counter != null) {
      counter.increment();
    }
  }

  static String label(Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }
}
