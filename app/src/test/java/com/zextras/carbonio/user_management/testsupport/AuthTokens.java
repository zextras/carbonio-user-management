// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.testsupport;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class AuthTokens {

  private AuthTokens() {}

  public static String token(String version, String keyHex, Map<String, String> claims) {
    String data = hexData(claims);
    return version
        + "_"
        + hmacHex(data, HexFormat.of().parseHex(keyHex))
        + "_"
        + data;
  }

  private static String hmacHex(String data, byte[] key) {
    try {
      Mac mac = Mac.getInstance("HmacSHA1");
      mac.init(new SecretKeySpec(key, "HmacSHA1"));
      return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  public static String hexData(Map<String, String> claims) {
    StringBuilder encoded = new StringBuilder();
    claims.forEach(
        (name, value) ->
            encoded
                .append(name)
                .append('=')
                .append(value.length())
                .append(':')
                .append(value)
                .append(';'));
    return HexFormat.of().formatHex(encoded.toString().getBytes(StandardCharsets.UTF_8));
  }

  /** Claims of a Zimbra token signed with {@link ZimbraLdap#KEY_HEX}, validity value 2. */
  public static Map<String, String> zimbraClaims(
      String accountId, String tokenId, long expiresAtMillis) {
    Map<String, String> claims = new LinkedHashMap<>();
    claims.put("id", accountId);
    claims.put("exp", Long.toString(expiresAtMillis));
    claims.put("type", "zimbra");
    claims.put("tid", tokenId);
    claims.put("vv", "2");
    claims.put("version", "carbonio");
    return claims;
  }

  public static String zimbra(String accountId, String tokenId, long expiresAtMillis) {
    return token(
        "0", ZimbraLdap.KEY_HEX, zimbraClaims(accountId, tokenId, expiresAtMillis));
  }
}
