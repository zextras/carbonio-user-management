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

| Key | Default | Description |
| --- | ------- | ----------- |
| `carbonio.mailbox.internal.host` | `127.78.0.5` | Host of the carbonio-mailbox-internal-api upstream (sidecar) |
| `carbonio.mailbox.internal.port` | `20001` | Port of the carbonio-mailbox-internal-api upstream (sidecar) |
| `carbonio.metrics.usage.refresh-interval` | `1h` | Refresh interval of every usage gauge. Read at startup: change it and restart. Quarkus duration such as 1h, 30m or PT6H, at least one second. Required when the service defines usage gauges |
| `carbonio.service-discover.host` | `127.0.0.1` | Host of the local Consul agent |
| `carbonio.service-discover.port` | `8500` | HTTP port of the local Consul agent |
| `carbonio.service.host` | `127.78.0.5` | Address the HTTP server of the service binds to |
| `carbonio.service.port` | `10000` | Port the HTTP server of the service listens on |

## Application Config

Overridable by Consul KV

| Key | Default | If not set | Description |
| --- | ------- | ---------- | ----------- |
| `carbonio-user-management/cache/userinfo-ttl` | `43200` |  | Time to live of the cached user information, in seconds; 0 disables the cache |
| `carbonio-user-management/cache/usermyself-ttl` | *(not set)* | Remaining validity of the token | Max time to live of the cached current-user information, in seconds, capped by the remaining validity of the token; 0 or a negative value disables the cache |
| `carbonio-user-management/server/idle-timeout` | *(not set)* | Quarkus default: 30 minutes | Idle HTTP connection timeout, in seconds |
| `carbonio-user-management/server/max-connections` | *(not set)* | Quarkus default: no limit | Max concurrent HTTP connections accepted by the server |
| `carbonio-user-management/server/max-threads` | *(not set)* | Quarkus default: max(8 x CPUs, 200) | Max threads of the Quarkus worker pool that runs blocking HTTP endpoints and GraphQL; service-specific pools are not affected |
| `carbonio-user-management/server/queue-size` | *(not set)* | Quarkus default: unbounded | Max requests queued waiting for a Quarkus worker thread; service-specific pools are not affected |

