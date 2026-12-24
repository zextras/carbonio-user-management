// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management;

import com.zextras.carbonio.user_management.testsupport.RedisTestServer;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.util.Map;

/**
 * Sets {@code zimbraEphemeralBackendURL} on the global config of the shared stack before the
 * application starts, and removes it when the application stops. The tokens are still issued by the
 * mailbox, which keeps writing them to LDAP.
 */
public abstract class EphemeralBackendTestResource implements QuarkusTestResourceLifecycleManager {

  abstract String url();

  @Override
  public Map<String, String> start() {
    new MailboxStackTestResource().start();
    MailboxStackTestResource.setGlobalConfig("zimbraEphemeralBackendURL", url());
    return Map.of();
  }

  @Override
  public void stop() {
    MailboxStackTestResource.setGlobalConfig("zimbraEphemeralBackendURL", null);
  }

  public static class Redis extends EphemeralBackendTestResource {
    @Override
    String url() {
      return RedisTestServer.url();
    }
  }

  public static class LdapDefault extends EphemeralBackendTestResource {
    @Override
    String url() {
      return "ldap://default";
    }
  }

  public static class MailboxRedis extends EphemeralBackendTestResource {
    @Override
    String url() {
      return MailboxRedisStack.start();
    }

    @Override
    public Map<String, String> start() {
      Map<String, String> config = super.start();
      MailboxStackTestResource.mailboxExec("zmprov fc config");
      return config;
    }

    @Override
    public void stop() {
      super.stop();
      MailboxStackTestResource.mailboxExec("zmprov fc config");
    }
  }
}
