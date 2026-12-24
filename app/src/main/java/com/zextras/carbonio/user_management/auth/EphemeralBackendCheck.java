// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import com.zextras.carbonio.user_management.auth.EphemeralBackend.Invalid;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;

@ApplicationScoped
public class EphemeralBackendCheck {

  private final ConfiguredTokenRegistry registry;

  @Inject
  public EphemeralBackendCheck(ConfiguredTokenRegistry registry) {
    this.registry = registry;
  }

  // After LdapAccessCheck, which proves that the global config is readable
  void onStart(@Observes @Priority(Interceptor.Priority.APPLICATION + 1) StartupEvent event) {
    verify();
  }

  public void verify() {
    if (registry.backend() instanceof Invalid invalid) {
      throw new IllegalStateException(invalid.reason());
    }
  }
}
