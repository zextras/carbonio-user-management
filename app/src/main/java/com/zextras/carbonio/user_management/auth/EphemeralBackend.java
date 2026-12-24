// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.auth;

import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_POOL_SIZE;
import static com.zextras.carbonio.user_management.UserManagementServiceConfig.DEFAULT_REDIS_PORT;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

sealed interface EphemeralBackend {

  Logger logger = LoggerFactory.getLogger(EphemeralBackend.class);

  Pattern DURATION = Pattern.compile("(\\d+)(ms|[hmsd])?");
  Pattern USER_INFO = Pattern.compile("//[^/@]*@");

  record Ldap() implements EphemeralBackend {}

  record Redis(String host, int port, int poolSize, long maxWaitMillis)
      implements EphemeralBackend {}

  record Invalid(String reason) implements EphemeralBackend {}

  static EphemeralBackend from(Entry config, long maxWaitCapMillis) {
    String url = config.getAttributeValue(ZimbraAttributes.EPHEMERAL_BACKEND_URL);
    if (url == null) {
      return new Ldap();
    }
    int colon = url.indexOf(':');
    String scheme = colon < 0 ? url : url.substring(0, colon);
    return switch (scheme) {
      case "ldap" -> new Ldap();
      case "redis" -> redis(url, config, maxWaitCapMillis);
      default ->
          new Invalid(
              ZimbraAttributes.EPHEMERAL_BACKEND_URL
                  + " has the unsupported value '"
                  + redact(url)
                  + "' (supported schemes: ldap, redis)");
    };
  }

  private static EphemeralBackend redis(String url, Entry config, long maxWaitCapMillis) {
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
    return new Redis(
        host,
        port,
        poolSize(config.getAttributeValue(ZimbraAttributes.SSDB_RESOURCE_POOL_SIZE)),
        maxWaitMillis(
            config.getAttributeValue(ZimbraAttributes.SSDB_RESOURCE_POOL_TIMEOUT),
            maxWaitCapMillis));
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

  static int poolSize(String raw) {
    if (raw != null) {
      try {
        int value = Integer.parseInt(raw.trim());
        if (value > 0) {
          return value;
        }
      } catch (NumberFormatException e) {
        logger.warn(
            "{} is not a number, using the default pool size {}",
            ZimbraAttributes.SSDB_RESOURCE_POOL_SIZE,
            DEFAULT_REDIS_POOL_SIZE);
        return DEFAULT_REDIS_POOL_SIZE;
      }
    }
    return DEFAULT_REDIS_POOL_SIZE;
  }

  static long maxWaitMillis(String raw, long capMillis) {
    long fallback = Math.min(DEFAULT_REDIS_POOL_MAX_WAIT_MILLIS, capMillis);
    if (raw == null) {
      return fallback;
    }
    long millis = durationMillis(raw);
    if (millis < 0) {
      logger.warn(
          "{} is not a valid duration, using the default wait of {} ms",
          ZimbraAttributes.SSDB_RESOURCE_POOL_TIMEOUT,
          fallback);
      return fallback;
    }
    if (millis == 0) {
      return fallback;
    }
    if (millis > capMillis) {
      logger.warn(
          "{} is {} ms, capped to {} ms like the LDAP pool wait",
          ZimbraAttributes.SSDB_RESOURCE_POOL_TIMEOUT,
          millis,
          capMillis);
      return capMillis;
    }
    return millis;
  }

  // Same grammar as mailbox DateUtil.getTimeInterval: no unit means seconds; -1 when invalid.
  static long durationMillis(String raw) {
    Matcher matcher = DURATION.matcher(raw);
    if (!matcher.matches()) {
      return -1;
    }
    try {
      long number = Long.parseLong(matcher.group(1));
      String unit = matcher.group(2) == null ? "s" : matcher.group(2);
      long factor =
          switch (unit) {
            case "ms" -> 1L;
            case "m" -> 60_000L;
            case "h" -> 3_600_000L;
            case "d" -> 86_400_000L;
            default -> 1_000L;
          };
      return Math.multiplyExact(number, factor);
    } catch (NumberFormatException | ArithmeticException e) {
      return -1;
    }
  }
}
