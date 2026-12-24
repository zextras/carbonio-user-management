<!--
SPDX-FileCopyrightText: 2026 2026 Zextras <https://www.zextras.com>

SPDX-License-Identifier: AGPL-3.0-only
-->

# Carbonio User Management Service

## Description
Quarkus microservice that exposes user profile data (UserInfo, UserMyself) via REST. Reads everything from LDAP (no mailbox calls) and caches it in Caffeine.

## Architecture
- **Multi-module Maven**: `sdk` (REST SDK generated from `app/docs/openapi.yaml`), `app` (Quarkus service)
- **Cache**: every value mailbox serves from a cache on these paths is cached here too, so UM puts no more load on LDAP than mailbox. All caches are Caffeine, in-process, per instance, `expireAfterWrite` = `cache.ttl` (seconds, default 900; 0 or negative disables all of them) and at most `cache.max-entries` entries each (default 100000, read once at startup); both keys are read through `CacheSettings` (TTL memoized for 60 s, so a Consul change applies without restart). The caches: `UserInfoCache` (by user id, plus an index by lowercased primary email, `zimbraMailAlias` and `zimbraOldMailAddress`), `UserMyselfCache` (by token; TTL is the smallest of `cache.ttl`, the remaining token lifetime and the remaining TTL of the account entry it was built from, and nothing is cached when that is 0), and in `CachedDirectory` the account (`AddressIndexedCache`: by id plus an index by primary address, alias and old address; missing ones not cached; one projection, `LdapDirectory.ACCOUNT_ATTRIBUTES`, serving `/id`, `/email`, the batch and `/myself`, so a user costs one LDAP read per TTL whatever the path order; the expiry of the entry travels with it). `/id` and `/email` misses and each id of a batch consult it before LDAP (the batch searches the rest with one OR query); an alias-domain address resolves cache first on the target like mailbox `getAccountByName`. Every account loaded warms `UserInfoCache` (aliases and old addresses included) for the remaining TTL of the source entry, never for a fresh full TTL, COS (by id and by name), domain (by name and by id, missing ones cached too), server (by name, missing ones cached too) and the global config (`cn=config`). The account is converted once, at load time, into an immutable `CompactAccount` (info fields, interned cos/domain/mail-host/locale references, aliases and old addresses, account-level settings keyed by the catalog's own strings, sorted `long[]` ids of the registered auth tokens), never the LDAP `Entry`: about 0.6 KB per cached user, plus about 8 bytes per registered token. A batch whose returned `zimbraId` values are not all distinct is an `AmbiguousMatchException`, like `/id`. Everything read from LDAP asks only for the attributes the code uses (`LdapDirectory.*_ATTRIBUTES`; add an attribute there when new code reads it); the COS projection is one superset serving both info and myself. Within one request (e.g. a batch) `AccountResolver` also memoizes each domain and COS. Feature and capability attributes (`carbonioFeature*`, `carbonioWsc*`, ...) are requested by name from the `mailbox-attribute-manager` catalog (`UserMapper.SETTING_ATTRIBUTES`), so a new one needs the catalog version bump
- **Upstream**: LDAP only (UnboundID pool built by the one factory `LdapConnectionPoolProducer.newPool`, modelled on mailbox's `LdapConnectionPool`: main `ldap/ldap-pool-size` (default 5) connections, master 1 (a constant), initial = max (with `createIfNecessary` off UnboundID never grows past the initial size), hard cap (a request waits up to `ldap/ldap-pool-max-wait` ms, default 2000, for a free connection and then fails on the 424 path; when connections were lost the pool first tries to open one for each missing slot, so after an outage there are at most size+1 connect attempts, each bounded by the connect timeout, before requests fail without touching LDAP), connect timeout `ldap/ldap-connect-timeout` ms (default 3000), response timeout `ldap/ldap-response-timeout` ms (default 3000) with `abandonOnTimeout`; the four Consul KV keys (under `carbonio-user-management/`, config keys `ldap.ldap-pool-size`, `ldap.ldap-pool-max-wait`, `ldap.ldap-connect-timeout`, `ldap.ldap-response-timeout`) are read once at startup by `LdapSettings` where the pools are built, so a change needs a restart, and a missing, non-numeric or non-positive value logs one WARN naming the key and the default and uses the default; the master pool uses the same max wait and timeouts; the health check below is not configurable; root-DSE background health check every 30 s with a 30 s maximum response time like mailbox (a slower read counts as a half-open connection and replaces it), and `LdapDirectory` runs every read on an explicitly checked-out connection like mailbox `ZLdapContext`: a request timeout (`TIMEOUT`) closes the connection (`discardConnection`) and fails the request, never retried (consumers time out at 5 s); the pool replaces it at the next checkout that finds no free connection, so the request fails right after the response timeout without waiting for a reconnect (mailbox `ZLdapContext` replaces it synchronously: an improvement over mailbox) and a black-holed server is failed over one checkout later; a lost connection (`ConnectionLossHealthCheck.isLost`: server down, connect, local, protocol, encoding, decoding errors) is replaced and the read retried once, a second loss is not retried again; any other error keeps the connection and is thrown, a non-LDAP failure releases it as defunct, and every path releases the connection exactly once (startup checks keep using the pool convenience methods); no server-side search time limit like mailbox; single-entry searches ask for two entries and a second match is a `AmbiguousMatchException`, answered 500), bound as the read-only `uid=carbonio-user-management,cn=appaccts,cn=zimbra` (its ACLs ship with carbonio-directory-server). URL and StartTLS come from localconfig through `package/carbonio-user-management-ldap-config` (ExecStartPre, written to `/run/carbonio-user-management/ldap.properties`); StartTLS follows mailbox's localconfig rule. The server set is built like mailbox `LdapServerPool.createServerSet` (`LdapServers.from`, resolved once at startup): a URL whose host resolves to more than one distinct address is replaced by those addresses in DNS order (without duplicates, unlike mailbox's HashSet), a host with one address or one that does not resolve keeps its name and is resolved on every connect; one server is a `SingleServerSet`, several a `FailoverServerSet` with reorder on failover. The optional `carbonio.ldap.master-url` (from `ldap_master_url`) gets a second pool (1 connection, same factory and options) used only for the registration reload of an account; it is the main pool when the key is absent or equal to `carbonio.ldap.url`. Bind DN and password are the Consul KV keys `ldap-username` and `ldap-password`, written by `package/carbonio-user-management-ldap-credentials` in pending-setups before the jar `--setup` (which restarts the service): it creates the entry as the LDAP admin and sets the password, nothing else, so the setup does not depend on the order in which packages are upgraded; `--rotate` sets a new password and restarts the service on that node only (the pool keeps the password it started with). At startup `LdapAccessCheck` reads `zimbraAuthTokenKey` of `cn=config,cn=zimbra` and `zimbraId` of the default COS: the same two reads are made on the master pool when it is a different pool from the main one; missing credentials, a rejected password or missing directory-server rules log one error and stop the service, and systemd restarts it every 15 s; the one exception is an unreachable master (a lost connection, a timeout or no connection available on the master pool only): like mailbox `UBIDLdapPoolConfig` UM logs one ERROR line and starts on `ldap_url`, and unlike mailbox it recovers by itself, because the master pool is built with `throwOnConnectFailure=false` and UnboundID creates the missing connection on demand, so registration reloads answer 424 until the master answers and succeed afterwards without a restart (an unreachable `ldap_url` stays fatal)
- **Auth tokens**: `/myself` verifies `ZM_AUTH_TOKEN` locally (HmacSHA1 with `zimbraAuthTokenKey` from the cached global config, expiry, `zimbraAuthTokens` registration; `zimbraAuthTokenValidityValue` is not checked, like mailbox `/internal/accounts/myself`); a key version missing from the cached config reloads `cn=config` from LDAP once, replaces the cached entry and retries, like mailbox `AuthTokenKey.getVersion`; `cn=config` reloads are single-flight: a request reuses a config read that started at or after its arrival, otherwise it joins or waits for the read in flight, so there is never more than one in flight per instance; the account comes from the cached account, and a token missing from its `zimbraAuthTokens` reloads it once from the LDAP master (like mailbox `ZimbraAuthToken.isRegistered`, `prov.reload(acct)`). `/myself` always uses the caches: the `bypassCache` query parameter was removed from the API (the SDK method is `internalUsersMyselfGet(String token)`); an old client that still sends `?bypassCache=true`, `=false` or `=` is served exactly like a plain request, because the endpoint ignores undeclared query parameters. Several sessions of one user work: all tokens of a user share the one cached account (one LDAP read per TTL in total, concurrent first requests coalesce on it), a new login costs one master reload then nothing, and a logged-out token keeps being served from its `UserMyselfCache` entry (and from the cached account, like mailbox with its 15-minute account cache) until the entry expires, then answers 401 while the other tokens keep answering 200
- **Endpoints**: REST `/internal/users/*` only: `myself`, `id/{id}`, `email/{email}` and the batch `POST /internal/users` (mesh-gated, no caller authorization); an LDAP failure answers 424 (one ERROR line, stack trace only at DEBUG), duplicate entries 500
- **Config**: Consul-backed via `carbonio-quarkus-extensions-bootstrap` (`ApplicationConfigService`)
- **Coalescing**: Concurrent requests for the same key are deduplicated via `ConcurrentHashMap<String, CompletableFuture>` in `UserService`; the leader checks the cache again before loading and waiters never run the loader: they wait at most the configured pool max wait + response timeout + 2 s and then fail with the 424 path (messages and logs name a fixed label such as `myself`, `email` or `id <uuid>`, never the key: the key of `/myself` is the auth token and the one of `/email` an address; LDAP failure messages likewise never carry the search filter, which holds the address); below that, `TtlCache` and `AddressIndexedCache` load outside any Caffeine/ConcurrentHashMap lock through `SingleFlight` (one in-flight future per key, one LDAP read per key, waiters bounded by the same budget and never loading, failed or null loads not cached), so a slow load never delays another key in the same hash bin

## Key Source Files
```
app/src/main/java/com/zextras/carbonio/user_management/
  UserManagementServiceConfig.java   — config keys, constants
  cache/CacheSettings.java           — `cache.ttl` and `cache.max-entries`, shared by every cache
  cache/TtlCache.java                — Caffeine cache with the shared TTL and size
  cache/AddressIndexedCache.java     — Caffeine cache by id with an address index (the account cache)
  cache/UserInfoCache.java           — Caffeine cache for UserInfo (by userId + address index)
  cache/UserMyselfCache.java         — Caffeine cache for UserMyself (by token + userId index)
  service/UserService.java           — orchestration: cache → UserDirectory (LDAP) fallback
  ldap/LdapDirectory.java            — raw LDAP reads (uncached), attribute projections
  ldap/CachedDirectory.java          — cached COS, domain, server, global config; address fixup
  ldap/CompactAccount.java           — immutable compact form of an account entry (what the account cache holds)
  ldap/AccountResolver.java          — account name (port of mailbox LdapDIT.dnToEmail), domain and COS per request
  ldap/UserMapper.java               — effective COS, locale (chain ending in the JVM default locale like mailbox, not a fixed "en"), features, capabilities as mailbox computes them
  auth/AuthTokenVerifier.java        — local ZM_AUTH_TOKEN verification
  rest/UserResource.java             — REST endpoint (myself's token is the `ZM_AUTH_TOKEN` header, `@HeaderParam`)
  ldap/LdapConnectionPoolProducer.java — LDAP pool (timeouts, StartTLS)
  ldap/LdapSettings.java             — `ldap/ldap-pool-size`, `-pool-max-wait`, `-connect-timeout`, `-response-timeout`, read once at startup, and the waiter budget derived from them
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
- `cache/ttl` replaces the two older keys; there is no migration for them
- Cache removal listeners run on the calling thread and keep an index entry when the cache already holds a newer value for that key (re-put after expiry); `UserInfoCache.getByEmail` also checks that the cached value holds the address; the address index lowercases every key and the lookup is made after `UserDirectory.normalizeEmail` (default domain, IDN, lowercase)
- `UserMapper` keys features and capabilities with the catalog's `String` instances (`SETTING_ATTRIBUTES`) so cached /myself entries share them
- `UserMyselfCache` enforces one-token-per-user via a reverse index
- Integration tests need a real Carbonio mailbox stack (Docker images from internal registry)
- `carbonio-quarkus-extensions-bootstrap` is declared explicitly in `app/pom.xml` because removing `carbonio-quarkus-extensions-rate-limit` (which used to pull it in transitively) would otherwise lose `ConfigKey`/`ApplicationConfigService` from compile scope
