// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management;

import com.github.dockerjava.api.model.Network.Ipam;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import redis.clients.jedis.Jedis;

/**
 * A Redis on the network of the mailbox stack. The mailbox and the application share one global
 * config attribute, so the URL uses the gateway of that network, which both the mailbox container
 * and the test host reach through the published port.
 */
public final class MailboxRedisStack {

  private static final int PORT = 6379;

  private static GenericContainer<?> redis;
  private static String url;

  private MailboxRedisStack() {}

  public static synchronized String start() {
    if (redis == null) {
      GenericContainer<?> started =
          new GenericContainer<>("redis:6.2.6")
              .withNetwork(MailboxStackTestResource.network())
              .withExposedPorts(PORT);
      started.start();
      Runtime.getRuntime().addShutdownHook(new Thread(started::stop));
      String gateway =
          DockerClientFactory.instance()
              .client()
              .inspectNetworkCmd()
              .withNetworkId(MailboxStackTestResource.network().getId())
              .exec()
              .getIpam()
              .getConfig()
              .stream()
              .map(Ipam.Config::getGateway)
              .filter(g -> g != null && !g.contains(":"))
              .findFirst()
              .orElseThrow();
      url = "redis://" + gateway + ":" + started.getMappedPort(PORT);
      redis = started;
    }
    return url;
  }

  public static Jedis connect() {
    return new Jedis(redis.getHost(), redis.getMappedPort(PORT));
  }
}
