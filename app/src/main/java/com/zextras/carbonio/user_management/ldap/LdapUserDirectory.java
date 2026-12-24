package com.zextras.carbonio.user_management.ldap;

import com.zextras.carbonio.user_management.auth.AuthTokenVerifier;
import com.zextras.carbonio.user_management.ldap.CachedDirectory.SessionAccount;
import com.zextras.carbonio.user_management.service.UserDirectory;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.IntStream;

@ApplicationScoped
public class LdapUserDirectory implements UserDirectory {

  private final CachedDirectory cached;
  private final AccountResolver resolver;
  private final AuthTokenVerifier tokenVerifier;
  private final Clock clock;

  @Inject
  public LdapUserDirectory(
      CachedDirectory cached,
      AccountResolver resolver,
      AuthTokenVerifier tokenVerifier,
      Clock clock) {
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
    return cached.accountById(userId).map(this::toEntry);
  }

  @Override
  public Optional<UserEntry> byEmail(String normalizedEmail) {
    return cached.accountByAddress(normalizedEmail).map(this::toEntry);
  }

  @Override
  public List<UserEntry> byIds(List<String> userIds) {
    List<SessionAccount> accounts = cached.accountsByIds(userIds);
    List<ResolvedAccount> resolved =
        resolver.resolveAll(accounts.stream().map(SessionAccount::account).toList());
    return IntStream.range(0, accounts.size())
        .mapToObj(i -> toEntry(resolved.get(i), accounts.get(i)))
        .toList();
  }

  @Override
  public Optional<AuthenticatedUser> byToken(String token) {
    return tokenVerifier
        .verify(token)
        .map(
            verified -> {
              ResolvedAccount resolved = resolver.resolve(verified.account().account());
              return new AuthenticatedUser(
                  UserMapper.toUserMyself(resolved, cached::serverByName),
                  verified.expiresAt() - clock.millis(),
                  toEntry(resolved, verified.account()),
                  verified.account().account().calendarResource());
            });
  }

  private UserEntry toEntry(SessionAccount account) {
    return toEntry(resolver.resolve(account.account()), account);
  }

  private UserEntry toEntry(ResolvedAccount resolved, SessionAccount account) {
    long remainingNanos = Math.max(0, account.expiresAtNanos() - cached.now());
    return new UserEntry(
        UserMapper.toUserInfo(resolved),
        List.of(resolved.account().addresses()),
        Duration.ofNanos(remainingNanos));
  }
}
