// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.testsupport;

import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class FakeTime {

  public static final long T0_MILLIS = 1_800_000_000_000L;

  private final AtomicLong nanos;

  public FakeTime() {
    this(0);
  }

  public FakeTime(long startNanos) {
    this.nanos = new AtomicLong(startNanos);
  }

  public Ticker ticker() {
    return nanos::get;
  }

  public long nanos() {
    return nanos.get();
  }

  public Clock clock() {
    return new Clock() {
      @Override
      public ZoneId getZone() {
        return ZoneOffset.UTC;
      }

      @Override
      public Clock withZone(ZoneId zone) {
        return this;
      }

      @Override
      public Instant instant() {
        return Instant.ofEpochMilli(millis());
      }

      @Override
      public long millis() {
        return T0_MILLIS + TimeUnit.NANOSECONDS.toMillis(nanos.get());
      }
    };
  }

  public void advance(Duration duration) {
    nanos.addAndGet(duration.toNanos());
  }

  public void setNanos(long value) {
    nanos.set(value);
  }

  public void advanceNanos(long amount) {
    nanos.addAndGet(amount);
  }
}
