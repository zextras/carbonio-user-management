// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.ldap.CachedDirectory;
import com.zextras.carbonio.user_management.ldap.CachedDirectory.SessionAccount;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LdapTokenRegistry implements TokenRegistry {

  private static final Logger logger = LoggerFactory.getLogger(LdapTokenRegistry.class);

  private final CachedDirectory cachedDirectory;

  public LdapTokenRegistry(CachedDirectory cachedDirectory) {
    this.cachedDirectory = cachedDirectory;
  }

  @Override
  public Optional<SessionAccount> authorize(
      Entry config, SessionAccount account, AuthTokenClaims token) {
    if (account.account().isRegistered(token.tokenId())) {
      return Optional.of(account);
    }
    Optional<SessionAccount> reloaded = cachedDirectory.reloadSessionAccount(token.accountId());
    if (reloaded.isEmpty() || !reloaded.get().account().isRegistered(token.tokenId())) {
      logger.debug("Auth token not registered on account {}", token.accountId());
      return Optional.empty();
    }
    return reloaded;
  }
}
