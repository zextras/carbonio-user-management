package com.zextras.carbonio.user_management.auth;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.ldap.CachedDirectory;
import com.zextras.carbonio.user_management.ldap.CachedDirectory.SessionAccount;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Mailbox /internal/accounts/myself checks plus the SOAP validity-value check.
@ApplicationScoped
public class AuthTokenVerifier {

  private static final Logger logger = LoggerFactory.getLogger(AuthTokenVerifier.class);
  private static final String HMAC_ALGORITHM = "HmacSHA1";

  private final CachedDirectory cachedDirectory;
  private final Clock clock;

  @Inject
  public AuthTokenVerifier(CachedDirectory cachedDirectory, Clock clock) {
    this.cachedDirectory = cachedDirectory;
    this.clock = clock;
  }

  public Optional<VerifiedToken> verify(String encoded, boolean bypassCache) {
    long arrival = cachedDirectory.now();
    Entry config = cachedDirectory.config();
    if (!knowsKeyVersion(encoded, config)) {
      config = cachedDirectory.reloadConfig(arrival);
    }
    Optional<AuthTokenClaims> claims = verifySignature(encoded, config);
    if (claims.isEmpty()) {
      return Optional.empty();
    }
    AuthTokenClaims token = claims.get();
    if (token.accountId() == null || token.expiresAt() == null) {
      return Optional.empty();
    }
    if (clock.millis() > token.expiresAt()) {
      logger.debug("Auth token expired");
      return Optional.empty();
    }
    Optional<SessionAccount> account =
        bypassCache
            ? cachedDirectory.reloadSessionAccount(token.accountId(), null)
            : cachedDirectory.sessionAccount(token.accountId());
    if (account.isEmpty()) {
      return Optional.empty();
    }
    if (token.isZimbraUser() && !isRegistered(account.get().entry(), token.tokenId())) {
      account = cachedDirectory.reloadSessionAccount(token.accountId(), null);
      if (account.isEmpty() || !isRegistered(account.get().entry(), token.tokenId())) {
        logger.debug("Auth token not registered on account {}", token.accountId());
        return Optional.empty();
      }
    }
    account = checkValidityValue(config, token, account.get());
    if (account.isEmpty()) {
      logger.debug("Auth token validity value mismatch on account {}", token.accountId());
      return Optional.empty();
    }
    return Optional.of(
        new VerifiedToken(account.get().entry(), token.expiresAt(), token.anyAdmin()));
  }

  private static boolean knowsKeyVersion(String encoded, Entry config) {
    int first = encoded.indexOf('_');
    if (first < 0) {
      return true;
    }
    String version = encoded.substring(0, first);
    return !isNumeric(version) || keys(config).containsKey(version);
  }

  private static boolean isNumeric(String version) {
    try {
      Long.parseLong(version);
      return true;
    } catch (NumberFormatException e) {
      return false;
    }
  }

  Optional<AuthTokenClaims> verifySignature(String encoded, Entry config) {
    int first = encoded.indexOf('_');
    int second = first < 0 ? -1 : encoded.indexOf('_', first + 1);
    if (second < 0) {
      return Optional.empty();
    }
    String version = encoded.substring(0, first);
    String hmac = encoded.substring(first + 1, second);
    String data = encoded.substring(second + 1);

    Optional<byte[]> key = Optional.ofNullable(keys(config).get(version));
    if (key.isEmpty()) {
      logger.debug("Unknown auth token key version {}", version);
      return Optional.empty();
    }
    byte[] expected = hmacHex(data, key.get()).getBytes(StandardCharsets.US_ASCII);
    if (!MessageDigest.isEqual(expected, hmac.getBytes(StandardCharsets.US_ASCII))) {
      return Optional.empty();
    }
    try {
      String decoded = new String(HexFormat.of().parseHex(data), StandardCharsets.UTF_8);
      return Optional.of(AuthTokenClaims.from(BlobMetaData.decode(decoded)));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  static Map<String, byte[]> keys(Entry config) {
    String[] values = config.getAttributeValues(ZimbraAttributes.AUTH_TOKEN_KEY);
    Map<String, byte[]> keys = new HashMap<>();
    if (values == null) {
      return keys;
    }
    for (String value : values) {
      String[] parts = value.split(":");
      if (parts.length != 3) {
        continue;
      }
      try {
        keys.put(Long.toString(Long.parseLong(parts[0])), HexFormat.of().parseHex(parts[2]));
      } catch (IllegalArgumentException e) {
        logger.warn("Ignoring a malformed zimbraAuthTokenKey value");
      }
    }
    return keys;
  }

  static String hmacHex(String data, byte[] key) {
    try {
      Mac mac = Mac.getInstance(HMAC_ALGORITHM);
      mac.init(new SecretKeySpec(key, HMAC_ALGORITHM));
      return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HmacSHA1 unavailable", e);
    }
  }

  private static boolean isRegistered(Entry account, String tokenId) {
    String[] registered = account.getAttributeValues(ZimbraAttributes.AUTH_TOKENS);
    if (registered == null) {
      return false;
    }
    for (String value : registered) {
      int bar = value.indexOf('|');
      if (bar > 0 && value.substring(0, bar).equals(tokenId)) {
        return true;
      }
    }
    return false;
  }

  private Optional<SessionAccount> checkValidityValue(
      Entry config, AuthTokenClaims token, SessionAccount account) {
    String enabled = config.getAttributeValue(ZimbraAttributes.AUTH_TOKEN_VALIDITY_VALUE_ENABLED);
    if ("FALSE".equalsIgnoreCase(enabled)) {
      return Optional.of(account);
    }
    int tokenValue = token.validityValue();
    int accountValue = validityValue(account.entry());
    if (accountValue == tokenValue) {
      return Optional.of(account);
    }
    Integer highestReloadedFor = account.highestValidityReloadedFor();
    if (accountValue > tokenValue
        || (highestReloadedFor != null && highestReloadedFor >= tokenValue)) {
      return Optional.empty();
    }
    return cachedDirectory
        .reloadSessionAccount(token.accountId(), tokenValue)
        .filter(reloaded -> validityValue(reloaded.entry()) == tokenValue);
  }

  private static int validityValue(Entry account) {
    String value = account.getAttributeValue(ZimbraAttributes.AUTH_TOKEN_VALIDITY_VALUE);
    try {
      return value == null ? -1 : Integer.parseInt(value);
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  public record VerifiedToken(Entry account, long expiresAt, boolean anyAdmin) {}
}
