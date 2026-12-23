<!--
SPDX-FileCopyrightText: 2026 2026 Zextras <https://www.zextras.com>

SPDX-License-Identifier: AGPL-3.0-only
-->

# Carbonio User Management Service

## Description
Quarkus microservice that exposes user profile data (UserInfo, UserMyself) via REST. Reads everything from LDAP (no mailbox calls) and caches it in Caffeine.

## Architecture
- **Multi-module Maven**: `sdk` (REST SDK generated from `app/docs/openapi.yaml`), `app` (Quarkus service)
- **Cache**: every value mailbox serves from a cache on these paths is cached here too, so UM puts no more load on LDAP than mailbox. All caches are Caffeine, in-process, per instance, `expireAfterWrite` = `cache.ttl` (seconds, default 900; 0 or negative disables all of them) and at most `cache.max-entries` entries each (default 100000, read once at startup); both keys are read through `CacheSettings` (TTL memoized for 60 s, so a Consul change applies without restart). The caches: `UserInfoCache` (by user id, plus an index by lowercased primary email, `zimbraMailAlias` and `zimbraOldMailAddress`), `UserMyselfCache` (by token; TTL is the smaller of `cache.ttl` and the remaining token lifetime), and in `CachedDirectory` the session account (by id, shared by all tokens of a user, missing ones not cached; myself plus token attributes, with the mailbox `highestValidityReloadedFor` marker), COS (by id and by name), domain (by name and by id, missing ones cached too), server (by name, missing ones cached too) and the global config (`cn=config`). Everything read from LDAP asks only for the attributes the code uses (`LdapDirectory.*_ATTRIBUTES`; add an attribute there when new code reads it); the COS projection is one superset serving both info and myself. Within one request (e.g. a batch) `AccountResolver` also memoizes each domain and COS. Feature and capability attributes (`carbonioFeature*`, `carbonioWsc*`, ...) are requested by name from the `mailbox-attribute-manager` catalog (`UserMapper.SETTING_ATTRIBUTES`), so a new one needs the catalog version bump
- **Upstream**: LDAP only (UnboundID pool), bound as the read-only `uid=carbonio-user-management,cn=appaccts,cn=zimbra` (its ACLs ship with carbonio-directory-server). URL and StartTLS come from localconfig through `package/carbonio-user-management-ldap-config` (ExecStartPre, written to `/run/carbonio-user-management/ldap.properties`); StartTLS follows mailbox's localconfig rule. Bind DN and password are the Consul KV keys `ldap-username` and `ldap-password`, written by `package/carbonio-user-management-ldap-credentials` in pending-setups before the jar `--setup` (which restarts the service): it creates the entry as the LDAP admin and sets the password, nothing else, so the setup does not depend on the order in which packages are upgraded; `--rotate` sets a new password and restarts the service on that node only (the pool keeps the password it started with). At startup `LdapAccessCheck` reads `zimbraAuthTokenKey` of `cn=config,cn=zimbra` and `zimbraId` of the default COS: missing credentials, a rejected password or missing directory-server rules log one error and stop the service, and systemd restarts it every 15 s
- **Auth tokens**: `/myself` verifies `ZM_AUTH_TOKEN` locally (HmacSHA1 with `zimbraAuthTokenKey` from the cached global config, expiry, `zimbraAuthTokens` registration, validity value); a key version missing from the cached config reloads `cn=config` from LDAP once, replaces the cached entry and retries, like mailbox `AuthTokenKey.getVersion`; the account comes from the cached session account, and a token missing from its `zimbraAuthTokens` reloads it from LDAP once (like mailbox `ZimbraAuthToken.isRegistered`), `bypassCache` reloads it too, a validity value higher than the account's reloads it only if the entry was not already reloaded for a value that high (like mailbox `Account.checkAuthTokenValidityValue`)
- **Endpoints**: REST `/internal/users/*` only: `myself`, `id/{id}`, `email/{email}` and the batch `POST /internal/users` (mesh-gated, no caller authorization); an LDAP failure answers 424
- **Config**: Consul-backed via `carbonio-quarkus-extensions-bootstrap` (`ApplicationConfigService`)
- **Coalescing**: Concurrent requests for the same key are deduplicated via `ConcurrentHashMap<String, CompletableFuture>` in `UserService`

## Key Source Files
```
app/src/main/java/com/zextras/carbonio/user_management/
  UserManagementServiceConfig.java   — config keys, constants
  cache/CacheSettings.java           — `cache.ttl` and `cache.max-entries`, shared by every cache
  cache/TtlCache.java                — Caffeine cache with the shared TTL and size, off when TTL <= 0
  cache/UserInfoCache.java           — Caffeine cache for UserInfo (by userId + address index)
  cache/UserMyselfCache.java         — Caffeine cache for UserMyself (by token + userId index)
  service/UserService.java           — orchestration: cache → UserDirectory (LDAP) fallback
  ldap/LdapDirectory.java            — raw LDAP reads (uncached), attribute projections
  ldap/CachedDirectory.java          — cached COS, domain, server, global config; address fixup
  ldap/AccountResolver.java          — account name (port of mailbox LdapDIT.dnToEmail), domain and COS per request
  ldap/UserMapper.java               — effective COS, locale, features, capabilities as mailbox computes them
  auth/AuthTokenVerifier.java        — local ZM_AUTH_TOKEN verification
  rest/UserResource.java             — REST endpoint (myself's token is the `ZM_AUTH_TOKEN` header, `@HeaderParam`)
  ldap/LdapConnectionPoolProducer.java — LDAP pool (timeouts, StartTLS)
```

## Build & Run
```bash
# Build (uber-jar)
mvn -pl app package -DskipTests

# Unit tests only
mvn verify -DskipITs

# Unit and integration tests (requires Docker)
mvn verify

# Integration tests only
mvn verify -DskipUTs

# Dev mode (requires docker/devmode compose)
mvn -pl app quarkus:dev
```

## Code Conventions
- Java 21, Jakarta EE (CDI, JAX-RS), Quarkus 3.40.1 (managed by `carbonio-quarkus-extensions-parent`)
- SPDX license headers on every file (`AGPL-3.0-only`)
- Records for immutable value types (`UserInfo`, `UserMyself`)
- Conventional commits (`feat:`, `fix:`, `chore:`)
- Unit tests: plain JUnit5 + Mockito (no CDI container)
- Integration tests: `@QuarkusIntegrationTest` + `MailboxStackTestResource` (Testcontainers); mailbox runs only to issue tokens and provision LDAP

## Things to Know
- Test and coverage standard (Surefire/Failsafe, JaCoCo, Sonar paths) comes from `carbonio-quarkus-extensions-parent`; do not add skip flags, `<argLine>` or JaCoCo executions. Extra JVM flags for tests and for the app started by `@QuarkusIntegrationTest` go in the `testJvmArgs` property of the root pom
- Caffeine TTL is read from Consul at insertion time (not at startup), memoized for 60s in `CacheSettings`; `cache.max-entries` is fixed when the caches are built, so changing it needs a restart
- `config/migration/V2__MigrateCacheTtlKeys` moves `cache/userinfo-ttl` to `cache/ttl` in Consul KV at setup and drops `cache/usermyself-ttl`
- Cache removal listeners run on the calling thread and keep an index entry when the cache already holds a newer value for that key (re-put after expiry); `UserInfoCache.getByEmail` also checks that the cached value holds the address; the address index lowercases every key and the lookup is made after `UserDirectory.normalizeEmail` (default domain, IDN, lowercase)
- `UserMapper` keys features and capabilities with the catalog's `String` instances (`SETTING_ATTRIBUTES`) so cached /myself entries share them
- `UserMyselfCache` enforces one-token-per-user via a reverse index
- Integration tests need a real Carbonio mailbox stack (Docker images from internal registry)
- `carbonio-quarkus-extensions-bootstrap` is declared explicitly in `app/pom.xml` because removing `carbonio-quarkus-extensions-rate-limit` (which used to pull it in transitively) would otherwise lose `ConfigKey`/`ApplicationConfigService` from compile scope
