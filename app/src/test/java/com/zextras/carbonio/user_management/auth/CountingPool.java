// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import com.zextras.carbonio.user_management.auth.EphemeralBackend.Redis;
import java.util.concurrent.atomic.AtomicInteger;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;

class CountingPool extends JedisPool {

  final Redis backend;
  final RedisSettings settings;
  final AtomicInteger borrows = new AtomicInteger();
  final AtomicInteger closes = new AtomicInteger();

  CountingPool(Redis backend, RedisSettings settings) {
    super(
        RedisTokenRegistry.poolConfig(settings),
        new HostAndPort(backend.host(), backend.port()),
        RedisTokenRegistry.clientConfig(settings));
    this.backend = backend;
    this.settings = settings;
  }

  @Override
  public Jedis getResource() {
    borrows.incrementAndGet();
    return super.getResource();
  }

  @Override
  public void close() {
    closes.incrementAndGet();
    super.close();
  }
}
