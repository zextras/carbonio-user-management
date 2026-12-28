// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_PORT;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;

sealed interface EphemeralBackend {

  Pattern USER_INFO = Pattern.compile("//[^/@]*@");

  record Ldap() implements EphemeralBackend {}

  record Redis(String host, int port) implements EphemeralBackend {}

  record Invalid(String reason) implements EphemeralBackend {}

  static EphemeralBackend from(Entry config) {
    String url = config.getAttributeValue(ZimbraAttributes.EPHEMERAL_BACKEND_URL);
    if (url == null) {
      return new Ldap();
    }
    int colon = url.indexOf(':');
    String scheme = colon < 0 ? url : url.substring(0, colon);
    return switch (scheme) {
      case "ldap" -> new Ldap();
      case "redis" -> redis(url);
      default ->
          new Invalid(
              ZimbraAttributes.EPHEMERAL_BACKEND_URL
                  + " has the unsupported value '"
                  + redact(url)
                  + "' (supported schemes: ldap, redis)");
    };
  }

  private static EphemeralBackend redis(String url) {
    String host;
    int port;
    try {
      URI uri = new URI(url);
      host = uri.getHost();
      port = uri.getPort() < 0 ? DEFAULT_REDIS_PORT : uri.getPort();
    } catch (URISyntaxException e) {
      return malformed(url);
    }
    if (host == null || host.isEmpty() || port < 1 || port > 65535) {
      return malformed(url);
    }
    if (host.startsWith("[") && host.endsWith("]")) {
      host = host.substring(1, host.length() - 1);
    }
    return new Redis(host, port);
  }

  private static Invalid malformed(String url) {
    return new Invalid(
        ZimbraAttributes.EPHEMERAL_BACKEND_URL
            + " has the malformed redis value '"
            + redact(url)
            + "' (expected redis://host[:port])");
  }

  private static String redact(String url) {
    return USER_INFO.matcher(url).replaceFirst("//***@");
  }
}
