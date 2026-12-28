// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.service;

@FunctionalInterface
public interface TokenRevocation {

  TokenRevocation NEVER = (token, calendarResource) -> false;

  boolean isRevoked(String token, boolean calendarResource);
}
