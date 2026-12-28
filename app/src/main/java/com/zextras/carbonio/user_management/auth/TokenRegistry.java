// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.ldap.CachedDirectory.SessionAccount;
import java.util.Optional;

public interface TokenRegistry {

  Optional<SessionAccount> authorize(Entry config, SessionAccount account, AuthTokenClaims token);

  default boolean revalidatesCachedResults() {
    return false;
  }

  default boolean isRegistered(boolean calendarResource, AuthTokenClaims token) {
    return true;
  }
}
