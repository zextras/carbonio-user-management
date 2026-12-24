// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import com.zextras.carbonio.user_management.ldap.CachedDirectory.SessionAccount;
import java.util.Optional;

public interface TokenRegistry {

  Optional<SessionAccount> authorize(SessionAccount account, AuthTokenClaims token);

  default boolean revalidatesCachedResults() {
    return false;
  }

  default boolean isRegistered(AuthTokenClaims token) {
    return true;
  }
}
