package com.zextras.carbonio.user_management.auth;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.ldap.CachedDirectory;
import com.zextras.carbonio.user_management.ldap.CachedDirectory.SessionAccount;
import com.zextras.carbonio.user_management.service.TokenRevocation;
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

// Mailbox /internal/accounts/myself checks.
@ApplicationScoped
public class AuthTokenVerifier implements TokenRevocation {

  private static final Logger logger = LoggerFactory.getLogger(AuthTokenVerifier.class);
  private static final String HMAC_ALGORITHM = "HmacSHA1";

  private final CachedDirectory cachedDirectory;
  private final Clock clock;
  private final TokenRegistry registry;

  public AuthTokenVerifier(CachedDirectory cachedDirectory, Clock clock) {
    this(cachedDirectory, clock, new LdapTokenRegistry(cachedDirectory));
  }

  @Inject
  public AuthTokenVerifier(CachedDirectory cachedDirectory, Clock clock, TokenRegistry registry) {
    this.cachedDirectory = cachedDirectory;
    this.clock = clock;
    this.registry = registry;
  }

  @Override
  public boolean isRevoked(String encoded) {
    if (!registry.revalidatesCachedResults()) {
      return false;
    }
    Optional<AuthTokenClaims> claims = decode(encoded);
    if (claims.isEmpty()) {
      return true;
    }
    if (!claims.get().isZimbraUser()) {
      return false;
    }
    Optional<SessionAccount> account = cachedDirectory.accountById(claims.get().accountId());
    return account.isEmpty() || !registry.isRegistered(account.get().account(), claims.get());
  }

  public Optional<VerifiedToken> verify(String encoded) {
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
    Optional<SessionAccount> account = cachedDirectory.accountById(token.accountId());
    if (account.isEmpty()) {
      return Optional.empty();
    }
    if (token.isZimbraUser()) {
      account = registry.authorize(config, account.get(), token);
      if (account.isEmpty()) {
        return Optional.empty();
      }
    }
    return Optional.of(new VerifiedToken(account.get(), token.expiresAt(), token.anyAdmin()));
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
      logger.debug("Unknown auth token key version");
      return Optional.empty();
    }
    byte[] expected = hmacHex(data, key.get()).getBytes(StandardCharsets.US_ASCII);
    if (!MessageDigest.isEqual(expected, hmac.getBytes(StandardCharsets.US_ASCII))) {
      return Optional.empty();
    }
    return claims(data);
  }

  // Only for a token string that already passed verifySignature, e.g. the key of a cached result.
  private static Optional<AuthTokenClaims> decode(String encoded) {
    int first = encoded.indexOf('_');
    int second = first < 0 ? -1 : encoded.indexOf('_', first + 1);
    return second < 0 ? Optional.empty() : claims(encoded.substring(second + 1));
  }

  private static Optional<AuthTokenClaims> claims(String data) {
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

  public record VerifiedToken(SessionAccount account, long expiresAt, boolean anyAdmin) {}
}
