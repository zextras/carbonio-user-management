// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import com.zextras.carbonio.user_management.ldap.DirectoryException;

public class TokenStoreUnavailableException extends DirectoryException {

  public TokenStoreUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
