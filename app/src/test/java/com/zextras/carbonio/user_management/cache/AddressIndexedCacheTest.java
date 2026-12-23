// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.cache;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AddressIndexedCacheTest {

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
  }

  @Test
  void aLoadedEntryIsIndexedAndALoaderReturningNullCachesNothing() {
    AddressIndexedCache<Account> cache = cache(10);

    Account loaded = cache.get("id-1", id -> new Account("a", List.of("a@x.com")));

    assertThat(cache.getByAddress("a@x.com")).contains(loaded);
    assertThat(cache.get("id-2", id -> null)).isNull();
    assertThat(cache.getById("id-2")).isEmpty();
  }

  @Test
  void anExpiredEntryAndItsAddressesAreGone() {
    AddressIndexedCache<Account> cache = cache(10);
    cache.put("id-1", new Account("a", List.of("a@x.com")));

    now.set(TimeUnit.SECONDS.toNanos(101));

    assertThat(cache.getById("id-1")).isEmpty();
    assertThat(cache.getByAddress("a@x.com")).isEmpty();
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
  }
}
