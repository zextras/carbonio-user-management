// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.testsupport;

import java.io.IOException;
import java.net.ServerSocket;
import org.testcontainers.containers.GenericContainer;
import redis.clients.jedis.Jedis;

public final class RedisTestServer {

  private static final String IMAGE = "redis:6.2.6";
  private static final int PORT = 6379;

  private static GenericContainer<?> container;
  private static boolean paused;

  private RedisTestServer() {}

  private static synchronized GenericContainer<?> container() {
    if (container == null) {
      GenericContainer<?> started = new GenericContainer<>(IMAGE).withExposedPorts(PORT);
      started.start();
      Runtime.getRuntime().addShutdownHook(new Thread(started::stop));
      container = started;
    }
    return container;
  }

  public static String host() {
    return container().getHost();
  }

  public static int port() {
    return container().getMappedPort(PORT);
  }

  public static String url() {
    return "redis://" + host() + ":" + port();
  }

  public static Jedis connect() {
    return new Jedis(host(), port());
  }

  public static synchronized void pause() {
    GenericContainer<?> redis = container();
    redis.getDockerClient().pauseContainerCmd(redis.getContainerId()).exec();
    paused = true;
  }

  public static synchronized void unpause() {
    if (paused) {
      GenericContainer<?> redis = container();
      redis.getDockerClient().unpauseContainerCmd(redis.getContainerId()).exec();
      paused = false;
    }
  }

  public static void killClientConnections() {
    try (Jedis jedis = connect()) {
      jedis.clientKill(
          new redis.clients.jedis.params.ClientKillParams()
              .type(redis.clients.jedis.args.ClientType.NORMAL)
              .skipMe(redis.clients.jedis.params.ClientKillParams.SkipMe.YES));
    }
  }

  public static int closedPort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
