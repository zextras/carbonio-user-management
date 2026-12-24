package com.zextras.carbonio.user_management.service;

import com.zextras.carbonio.user_management.record.UserInfo;
import com.zextras.carbonio.user_management.record.UserMyself;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

public interface UserDirectory {

  String normalizeEmail(String email);

  Optional<UserEntry> byId(String userId);

  Optional<UserEntry> byEmail(String normalizedEmail);

  List<UserEntry> byIds(List<String> userIds);

  Optional<AuthenticatedUser> byToken(String token);

  record UserEntry(UserInfo info, List<String> aliases, Duration cacheTtl) {}

  record AuthenticatedUser(
      UserMyself myself, long sessionLifetimeMs, UserEntry userEntry, boolean calendarResource) {
    public AuthenticatedUser(UserMyself myself, long sessionLifetimeMs, UserEntry userEntry) {
      this(myself, sessionLifetimeMs, userEntry, false);
    }
  }
}
