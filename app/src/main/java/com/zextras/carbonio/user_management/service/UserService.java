// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.service;

import com.zextras.carbonio.user_management.auth.RedisSettings;
import com.zextras.carbonio.user_management.cache.UserInfoCache;
import com.zextras.carbonio.user_management.cache.UserMyselfCache;
import com.zextras.carbonio.user_management.ldap.DirectoryException;
import com.zextras.carbonio.user_management.ldap.LdapSettings;
import com.zextras.carbonio.user_management.record.UserInfo;
import com.zextras.carbonio.user_management.record.UserMyself;
import com.zextras.carbonio.user_management.service.UserDirectory.AuthenticatedUser;
import com.zextras.carbonio.user_management.service.UserDirectory.UserEntry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@ApplicationScoped
public class UserService {

  private static final Logger logger = LoggerFactory.getLogger(UserService.class);

  private final UserDirectory directory;
  private final UserInfoCache userInfoCache;
  private final UserMyselfCache userMyselfCache;
  private final TokenRevocation revocation;
  private final Duration waitBudget;
  private final Duration myselfWaitBudget;

  // Coalescing maps: prevent concurrent calls for the same key.
  private final ConcurrentHashMap<String, CompletableFuture<Optional<UserInfo>>> inflightById =
      new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, CompletableFuture<Optional<UserInfo>>> inflightByEmail =
      new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, CompletableFuture<Optional<UserMyself>>> inflightMyself =
      new ConcurrentHashMap<>();

  @Inject
  public UserService(
      UserDirectory directory,
      UserInfoCache userInfoCache,
      UserMyselfCache userMyselfCache,
      LdapSettings ldapSettings,
      RedisSettings redisSettings,
      TokenRevocation revocation) {
    this(
        directory,
        userInfoCache,
        userMyselfCache,
        ldapSettings.waitBudget(),
        myselfWaitBudget(ldapSettings, redisSettings),
        revocation);
  }

  public UserService(
      UserDirectory directory,
      UserInfoCache userInfoCache,
      UserMyselfCache userMyselfCache,
      LdapSettings ldapSettings,
      TokenRevocation revocation) {
    this(directory, userInfoCache, userMyselfCache, ldapSettings.waitBudget(), revocation);
  }

  public UserService(
      UserDirectory directory,
      UserInfoCache userInfoCache,
      UserMyselfCache userMyselfCache,
      LdapSettings ldapSettings) {
    this(
        directory,
        userInfoCache,
        userMyselfCache,
        ldapSettings.waitBudget(),
        TokenRevocation.NEVER);
  }

  UserService(
      UserDirectory directory,
      UserInfoCache userInfoCache,
      UserMyselfCache userMyselfCache,
      Duration waitBudget) {
    this(directory, userInfoCache, userMyselfCache, waitBudget, TokenRevocation.NEVER);
  }

  UserService(
      UserDirectory directory,
      UserInfoCache userInfoCache,
      UserMyselfCache userMyselfCache,
      Duration waitBudget,
      TokenRevocation revocation) {
    this(directory, userInfoCache, userMyselfCache, waitBudget, waitBudget, revocation);
  }

  UserService(
      UserDirectory directory,
      UserInfoCache userInfoCache,
      UserMyselfCache userMyselfCache,
      Duration waitBudget,
      Duration myselfWaitBudget,
      TokenRevocation revocation) {
    this.directory = directory;
    this.userInfoCache = userInfoCache;
    this.userMyselfCache = userMyselfCache;
    this.waitBudget = waitBudget;
    this.myselfWaitBudget = myselfWaitBudget;
    this.revocation = revocation;
  }

  static Duration myselfWaitBudget(LdapSettings ldapSettings, RedisSettings redisSettings) {
    return ldapSettings
        .waitBudget()
        .plusMillis(redisSettings.poolMaxWaitMillis() + redisSettings.responseTimeoutMillis());
  }

  public Optional<UserMyself> getUserMyself(String token) {
    logger.debug("GetUserMyself requested");

    Optional<UserMyself> cached = userMyselfCache.getByToken(token);
    if (cached.isPresent()) {
      if (revocation.isRevoked(token, userMyselfCache.isCalendarResource(token))) {
        userMyselfCache.invalidateByToken(token);
        logger.debug("GetUserMyself: cached token no longer registered");
        return Optional.empty();
      }
      logger.debug("GetUserMyself cache hit");
      return cached;
    }

    return coalesce(
        inflightMyself,
        token,
        "myself",
        myselfWaitBudget,
        () -> userMyselfCache.getByToken(token).filter(m -> !revoked(token)),
        () -> loadUserMyself(token));
  }

  private boolean revoked(String token) {
    if (!revocation.isRevoked(token, userMyselfCache.isCalendarResource(token))) {
      return false;
    }
    userMyselfCache.invalidateByToken(token);
    return true;
  }

  private Optional<UserMyself> loadUserMyself(String token) {
    Optional<AuthenticatedUser> authenticated = directory.byToken(token);
    if (authenticated.isEmpty()) {
      logger.debug("GetUserMyself: token rejected");
      return Optional.empty();
    }
    UserMyself myself = authenticated.get().myself();
    UserEntry userEntry = authenticated.get().userEntry();
    cacheEntry(userEntry);
    long lifetimeMs =
        Math.min(authenticated.get().sessionLifetimeMs(), userEntry.cacheTtl().toMillis());
    if (lifetimeMs > 0) {
      long expiresAt = userMyselfCache.computeExpiresAt(lifetimeMs);
      myself =
          cacheMyself(
              myself.userId(), token, myself, expiresAt, authenticated.get().calendarResource());
    }
    logger.debug("GetUserMyself resolved from the directory for userId {}", myself.userId());
    return Optional.of(myself);
  }

  public Optional<UserInfo> getUserById(String userId) {
    logger.debug("GetUserById requested: {}", userId);

    Optional<UserInfo> cached = userInfoCache.getByUserId(userId);
    if (cached.isPresent()) {
      return cached;
    }

    // Coalesce concurrent lookups for the same userId
    return coalesce(
        inflightById,
        userId,
        "id " + userId,
        waitBudget,
        () -> userInfoCache.getByUserId(userId),
        () -> directory.byId(userId).map(this::cacheEntry));
  }

  public Optional<UserInfo> getUserByEmail(String email) {
    logger.debug("GetUserByEmail requested");

    String address = directory.normalizeEmail(email);
    Optional<UserInfo> cached = userInfoCache.getByEmail(address);
    if (cached.isPresent()) {
      return cached;
    }

    // Coalesce concurrent lookups for the same email
    return coalesce(
        inflightByEmail,
        address,
        "email",
        waitBudget,
        () -> userInfoCache.getByEmail(address),
        () -> directory.byEmail(address).map(this::cacheEntry));
  }

  public List<UserInfo> getUsers(List<String> userIds) {
    List<String> uniqueIds = userIds.stream().distinct().toList();
    Map<String, UserInfo> results = new HashMap<>();

    List<String> misses = new ArrayList<>();
    for (String userId : uniqueIds) {
      userInfoCache
          .getByUserId(userId)
          .ifPresentOrElse(info -> results.put(userId, info), () -> misses.add(userId));
    }

    if (!misses.isEmpty()) {
      for (UserEntry entry : directory.byIds(misses)) {
        results.put(entry.info().userId(), cacheEntry(entry));
      }
    }

    // Return in original order, skipping not-found
    return uniqueIds.stream().filter(results::containsKey).map(results::get).toList();
  }

  // -- Cache helpers --

  private UserInfo cacheEntry(UserEntry entry) {
    if (userInfoCache.isCacheEnabled()) {
      userInfoCache.put(entry.info(), entry.aliases(), entry.cacheTtl());
    }
    return entry.info();
  }

  private UserMyself cacheMyself(
      String userId, String token, UserMyself myself, long expiresAt, boolean calendarResource) {
    if (!userMyselfCache.isCacheEnabled()) {
      return myself;
    }
    userMyselfCache.put(token, userId, myself, expiresAt, calendarResource);
    return myself;
  }

  private <V> Optional<V> coalesce(
      ConcurrentHashMap<String, CompletableFuture<Optional<V>>> inflight,
      String key,
      String label,
      Duration budget,
      Supplier<Optional<V>> cached,
      Supplier<Optional<V>> loader) {
    CompletableFuture<Optional<V>> future = new CompletableFuture<>();
    CompletableFuture<Optional<V>> existing = inflight.putIfAbsent(key, future);
    if (existing != null) {
      return await(existing, label, budget);
    }
    try {
      Optional<V> result = cached.get();
      if (result.isEmpty()) {
        result = loader.get();
      }
      future.complete(result);
      return result;
    } catch (RuntimeException | Error e) {
      future.completeExceptionally(e);
      throw e;
    } finally {
      inflight.remove(key, future);
    }
  }

  private <V> Optional<V> await(
      CompletableFuture<Optional<V>> leader, String label, Duration budget) {
    try {
      return leader.get(budget.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      throw new DirectoryException("Timed out waiting for the in-flight load of " + label, e);
    } catch (ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof RuntimeException re) {
        throw re;
      }
      throw new DirectoryException("In-flight load failed for " + label, cause);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new DirectoryException("Interrupted waiting for the in-flight load of " + label, e);
    }
  }
}
