// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.config.migration;

import com.zextras.carbonio.quarkus.extensions.bootstrap.setup.migration.ConfigMigration;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Drops the two old cache TTL keys, the runner deletes them; the single {@code cache/ttl} starts
 * from its default:
 *
 * <ul>
 *   <li>{@code cache/userinfo-ttl} is not copied to {@code cache/ttl}: {@code cache/ttl} now
 *       applies to every cache and must be positive, so an old 0 or a long user-info value would
 *       change the behaviour of all of them
 *   <li>{@code cache/usermyself-ttl} has no replacement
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
        PREFIX + "cache/userinfo-ttl", (key, value) -> {},
        PREFIX + "cache/usermyself-ttl", (key, value) -> {});
  }
}
