package com.zextras.carbonio.user_management.service;

import com.zextras.carbonio.user_management.record.UserInfo;
import com.zextras.carbonio.user_management.record.UserMyself;
import java.util.List;
import java.util.Optional;

public interface UserDirectory {

  String normalizeEmail(String email);

  Optional<UserEntry> byId(String userId);

  Optional<UserEntry> byEmail(String normalizedEmail);

  List<UserEntry> byIds(List<String> userIds);

  Optional<AuthenticatedUser> byToken(String token, boolean bypassCache);

  record UserEntry(UserInfo info, List<String> aliases) {}

  record AuthenticatedUser(UserMyself myself, long sessionLifetimeMs) {}
}
