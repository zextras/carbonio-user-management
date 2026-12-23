// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.config.migration;

import com.zextras.carbonio.quarkus.extensions.bootstrap.setup.migration.ConfigMigration;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Replaces the two cache TTL keys with the single {@code cache/ttl}:
 *
 * <ul>
 *   <li>{@code cache/userinfo-ttl} → {@code cache/ttl}
 *   <li>{@code cache/usermyself-ttl} → dropped, the runner deletes it
 * </ul>
 */
public class V2__MigrateCacheTtlKeys extends ConfigMigration {

  static final String PREFIX = "carbonio-user-management/";

  @Override
  protected Map<String, BiConsumer<String, String>> networkingMigrations() {
    return Map.of();
  }

  @Override
  protected Map<String, BiConsumer<String, String>> applicationMigrations() {
    return Map.of(
        PREFIX + "cache/userinfo-ttl",
        this::renameToTtl,
        PREFIX + "cache/usermyself-ttl",
        (key, value) -> {});
  }

  private void renameToTtl(String key, String value) {
    applicationConfig.set(PREFIX + "cache/ttl", value);
  }
}
