// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.auth.EphemeralBackend.Invalid;
import com.zextras.carbonio.user_management.ldap.CachedDirectory;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@ApplicationScoped
public class EphemeralBackendCheck {

  private static final Logger logger = LoggerFactory.getLogger(EphemeralBackendCheck.class);

  private final CachedDirectory cachedDirectory;
  private final ConfiguredTokenRegistry registry;

  @Inject
  public EphemeralBackendCheck(CachedDirectory cachedDirectory, ConfiguredTokenRegistry registry) {
    this.cachedDirectory = cachedDirectory;
    this.registry = registry;
  }

  // After LdapAccessCheck, which proves that the global config is readable
  void onStart(@Observes @Priority(Interceptor.Priority.APPLICATION + 1) StartupEvent event) {
    verify();
  }

  public void verify() {
    Entry config = cachedDirectory.config();
    if (config.getAttributeValue(ZimbraAttributes.EPHEMERAL_BACKEND_URL) == null) {
      logger.warn(
          "{} is not visible: assuming ldap like mailbox does when it is empty; an installation"
              + " that keeps its tokens in Redis needs the carbonio-directory-server rule that"
              + " lets this service read it",
          ZimbraAttributes.EPHEMERAL_BACKEND_URL);
    }
    if (registry.start(config) instanceof Invalid invalid) {
      logger.error("{}: refusing to start", invalid.reason());
      throw new IllegalStateException(invalid.reason());
    }
  }
}
