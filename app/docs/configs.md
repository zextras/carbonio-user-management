# Default Configuration

## Sidecar Config

Overridable by `/etc/zextras/service-discover/carbonio-user-management.env`, one `KEY=value` per line.
Invalid values are ignored and the default is used.
The service-discover hcl is generated from a packaged template by `carbonio-user-management-setup`, which applies the changes: do not edit the hcl by hand.

| Key | Default | Description |
| --- | ------- | ----------- |
| `CHECK_TIMEOUT` | `1s` | Timeout of the Consul health check |
| `CHECK_INTERVAL` | `5s` | Interval between two Consul health checks |

## Logging Config

Logs are visible by default with `journalctl -u carbonio-user-management`.

Overridable by `/etc/carbonio/user-management/config.properties`

| Key | Default | Description |
| --- | ------- | ----------- |
| `quarkus.log.level` | `INFO` | Root log level: OFF, FATAL, ERROR, WARN, INFO, DEBUG, TRACE or ALL |
| `quarkus.log.console.format` | `%d{yyyy-MM-dd HH:mm:ss,SSS} %-5p [%c] (%t) %s%e%n` | Format of the console lines (journald); %d{...} sets the date and time |
| `quarkus.log.file.enabled` | `false` | Enables the log file |
| `quarkus.log.file.path` | `quarkus.log` | Path of the log file; must be absolute and writable by the user the service runs as, e.g. /var/log/carbonio/user-management/user-management.log; the relative default resolves against / and cannot be written |
| `quarkus.log.file.format` | `%d{yyyy-MM-dd HH:mm:ss,SSS} %h %N[%i] %-5p [%c{3.}] (%t) %s%e%n` | Format of the log file lines; %d{...} sets the date and time |
| `quarkus.log.file.rotation.max-file-size` | `10M` | Size at which the log file is rotated |
| `quarkus.log.file.rotation.max-backup-index` | `5` | Number of rotated log files kept |

## Networking Config

Overridable by `/etc/carbonio/user-management/config.properties`

| Key | Default | If not set | Description |
| --- | ------- | ---------- | ----------- |
| `carbonio.ldap.master-url` | *(not set)* | The main LDAP URLs are used | LDAP master URLs, space separated, used only to reload an account when an auth token is not registered on its cached copy (mailbox reloads it from the master); written at every start from the localconfig key ldap_master_url by /usr/libexec/carbonio-user-management/ldap-config |
| `carbonio.ldap.starttls` | *(not set)* | No StartTLS on ldap:// URLs | Whether to use StartTLS on ldap:// URLs; written at every start from localconfig with the same rule mailbox uses |
| `carbonio.ldap.url` | *(not set)* | The service does not start | LDAP server URLs, space separated; written at every start from the localconfig key ldap_url by /usr/libexec/carbonio-user-management/ldap-config |
| `carbonio.service-discover.host` | `127.0.0.1` |  | Host of the local Consul agent |
| `carbonio.service-discover.port` | `8500` |  | HTTP port of the local Consul agent |
| `carbonio.service.host` | `127.78.0.5` |  | Address the HTTP server of the service binds to |
| `carbonio.service.port` | `10000` |  | Port the HTTP server of the service listens on |

## Application Config

Overridable by Consul KV

| Key | Default | If not set | Description |
| --- | ------- | ---------- | ----------- |
| `carbonio-user-management/cache/max-entries` | `100000` |  | Maximum number of entries of each cache; read once at startup, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/cache/ttl` | `900` |  | Time to live, in seconds, of every cached value (users, COS, domains, servers, global config); a current-user entry never outlives its token; 0 or a negative value disables all caches; read once at startup, a change needs a restart; a missing or non-numeric value logs a warning and uses the default |
| `carbonio-user-management/ldap-password` | *(not set)* | The service does not start | LDAP bind password, written by carbonio-user-management-setup |
| `carbonio-user-management/ldap-username` | *(not set)* | The service does not start | LDAP bind DN, written by carbonio-user-management-setup |
| `carbonio-user-management/ldap/ldap-connect-timeout` | `3000` |  | Milliseconds allowed to open an LDAP connection; read once at startup when the pool is built, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/ldap/ldap-health-check-interval` | `30000` |  | Milliseconds between two background health checks of the idle LDAP connections (a read of the root DSE, like mailbox); read once at startup, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/ldap/ldap-health-check-max-response` | `30000` |  | Milliseconds the background health check waits for the root DSE before it replaces the connection; read once at startup, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/ldap/ldap-master-pool-size` | `1` |  | LDAP connections to the master, fixed, used only when ldap_master_url differs from ldap_url, to reload an account whose auth token is not registered on its cached copy; read once at startup, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/ldap/ldap-pool-max-wait` | `2000` |  | Milliseconds a request waits for a free LDAP connection before it fails with HTTP 424 without touching LDAP; read once at startup when the pool is built, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/ldap/ldap-pool-size` | `5` |  | LDAP connections per instance, fixed (initial and maximum size, the pool never opens more); read once at startup when the pool is built, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/ldap/ldap-response-timeout` | `3000` |  | Milliseconds to wait for an LDAP response; the operation is then abandoned on the server; read once at startup when the pool is built, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/redis/redis-connect-timeout` | `1000` |  | Milliseconds allowed to open a Redis connection; read once at startup, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/redis/redis-pool-max-wait` | `1000` |  | Milliseconds a request waits for a free Redis connection before it fails with HTTP 424; read once at startup, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/redis/redis-pool-size` | `8` |  | Maximum Redis connections per instance, used only when zimbraEphemeralBackendURL points to Redis; read once at startup, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/redis/redis-response-timeout` | `1000` |  | Milliseconds to wait for a Redis response before the request fails with HTTP 424; read once at startup, a change needs a restart; a missing, non-numeric or non-positive value logs a warning and uses the default |
| `carbonio-user-management/server/idle-timeout` | *(not set)* | Quarkus default: 30 minutes | Idle HTTP connection timeout, in seconds |
| `carbonio-user-management/server/max-connections` | *(not set)* | Quarkus default: no limit | Max concurrent HTTP connections accepted by the server |
| `carbonio-user-management/server/max-threads` | *(not set)* | Quarkus default: max(8 x CPUs, 200) | Max threads of the Quarkus worker pool that runs blocking HTTP endpoints and GraphQL; service-specific pools are not affected |
| `carbonio-user-management/server/queue-size` | *(not set)* | Quarkus default: unbounded | Max requests queued waiting for a Quarkus worker thread; service-specific pools are not affected |

