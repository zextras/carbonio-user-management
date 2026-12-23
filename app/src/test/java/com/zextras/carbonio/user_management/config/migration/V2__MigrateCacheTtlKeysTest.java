// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.config.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.zextras.carbonio.quarkus.extensions.bootstrap.setup.migration.ConfigStore;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;

class V2__MigrateCacheTtlKeysTest {

  private static final class Probe extends V2__MigrateCacheTtlKeys {
    final Map<String, String> written = new HashMap<>();

    Map<String, BiConsumer<String, String>> entries() {
      ConfigStore store = written::put;
      applicationConfig = store;
      return applicationMigrations();
    }

    Map<String, BiConsumer<String, String>> networking() {
      return networkingMigrations();
    }
  }

  @Test
  void migratesTheFullKvPathsOfTheTwoOldKeys() {
    assertThat(new Probe().entries().keySet())
        .containsExactlyInAnyOrder(
            "carbonio-user-management/cache/userinfo-ttl",
            "carbonio-user-management/cache/usermyself-ttl");
  }

  @Test
  void userinfoTtlIsDroppedWithoutBecomingTheSharedTtl() {
    for (String old : new String[] {"43200", "0"}) {
      Probe probe = new Probe();

      probe
          .entries()
          .get("carbonio-user-management/cache/userinfo-ttl")
          .accept("carbonio-user-management/cache/userinfo-ttl", old);

      assertThat(probe.written).isEmpty();
    }
  }

  @Test
  void usermyselfTtlIsDroppedWithoutWriting() {
    Probe probe = new Probe();

    probe
        .entries()
        .get("carbonio-user-management/cache/usermyself-ttl")
        .accept("carbonio-user-management/cache/usermyself-ttl", "600");

    assertThat(probe.written).isEmpty();
  }

  @Test
  void hasNoNetworkingMigrations() {
    assertThat(new Probe().networking()).isEmpty();
  }

  @Test
  void followsTheMigrationNamingConvention() {
    assertThat(V2__MigrateCacheTtlKeys.class.getSimpleName()).matches("V(\\d+)__\\w+");
  }
}
