package com.zextras.carbonio.user_management.ldap;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.auth.AuthTokenVerifier;
import com.zextras.carbonio.user_management.service.UserDirectory;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

@ApplicationScoped
public class LdapUserDirectory implements UserDirectory {

  private final LdapDirectory directory;
  private final CachedDirectory cached;
  private final AccountResolver resolver;
  private final AuthTokenVerifier tokenVerifier;
  private final Clock clock;

  @Inject
  public LdapUserDirectory(
      LdapDirectory directory,
      CachedDirectory cached,
      AccountResolver resolver,
      AuthTokenVerifier tokenVerifier,
      Clock clock) {
    this.directory = directory;
    this.cached = cached;
    this.resolver = resolver;
    this.tokenVerifier = tokenVerifier;
    this.clock = clock;
  }

  @Override
  public String normalizeEmail(String email) {
    return cached.fixupAddress(email).toLowerCase(Locale.ROOT);
  }

  @Override
  public Optional<UserEntry> byId(String userId) {
    return directory
        .accountById(userId, LdapDirectory.ACCOUNT_INFO_ATTRIBUTES)
        .map(resolver::resolve)
        .map(LdapUserDirectory::toEntry);
  }

  @Override
  public Optional<UserEntry> byEmail(String normalizedEmail) {
    return cached
        .accountByAddress(normalizedEmail)
        .map(resolver::resolve)
        .map(LdapUserDirectory::toEntry);
  }

  @Override
  public List<UserEntry> byIds(List<String> userIds) {
    return resolver
        .resolveAll(directory.accountsByIds(userIds, LdapDirectory.ACCOUNT_INFO_ATTRIBUTES))
        .stream()
        .map(LdapUserDirectory::toEntry)
        .toList();
  }

  @Override
  public Optional<AuthenticatedUser> byToken(String token) {
    return tokenVerifier
        .verify(token, LdapDirectory.ACCOUNT_MYSELF_ATTRIBUTES)
        .map(
            verified ->
                new AuthenticatedUser(
                    UserMapper.toUserMyself(
                        resolver.resolve(verified.account()), cached::serverByName),
                    verified.expiresAt() - clock.millis()));
  }

  private static UserEntry toEntry(ResolvedAccount account) {
    Entry entry = account.account();
    return new UserEntry(
        UserMapper.toUserInfo(account),
        Stream.concat(
                values(entry, ZimbraAttributes.MAIL_ALIAS),
                values(entry, ZimbraAttributes.OLD_MAIL_ADDRESS))
            .toList());
  }

  private static Stream<String> values(Entry entry, String attribute) {
    String[] values = entry.getAttributeValues(attribute);
    return values == null ? Stream.empty() : Stream.of(values);
  }
}
