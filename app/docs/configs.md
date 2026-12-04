# Default Configuration

<!-- hand-written: start -->
## Sidecar Config

Overridable by `/etc/zextras/service-discover/carbonio-user-management.env`, one `KEY=value` per line.
Invalid values are ignored and the default is used.
The service-discover hcl is generated from a packaged template by `carbonio-user-management-setup`, which applies the changes: do not edit the hcl by hand.

| Key | Default | Description |
| --- | ------- | ----------- |
| `CHECK_TIMEOUT` | `1s` | Timeout of the Consul health check |
| `CHECK_INTERVAL` | `5s` | Interval between two Consul health checks |
<!-- hand-written: end -->

## Networking Config

Overridable by `/etc/carbonio/user-management/config.properties`

Keys are written without the `networking-config.` prefix.

| Key | Default | Description |
| --- | ------- | ----------- |
| `carbonio.mailbox.internal.host` | `127.78.0.5` |  |
| `carbonio.mailbox.internal.port` | `20001` |  |
| `carbonio.service-discover.host` | `127.0.0.1` | Host of the local Consul agent |
| `carbonio.service-discover.port` | `8500` | HTTP port of the local Consul agent |
| `carbonio.service.host` | `127.78.0.5` | Address the HTTP server of the service binds to |
| `carbonio.service.port` | `10000` | Port the HTTP server of the service listens on |

### Other keys in `/etc/carbonio/user-management/config.properties`

Any other key is passed to Quarkus unchanged, with precedence over `application.properties`; environment variables and `-D` still win. A restart is needed.

Keys that cannot be applied are ignored, with a warning in the journal: blank values, `carbonio.*` keys not declared above, keys written with the `networking-config.` prefix, profile-specific keys (`%...`), `application-config.*` (Consul KV) and `hierarchical-config.*` (admin panel).

Keys the bootstrap derives are ignored only when it derives them; otherwise the value in this file applies:

- `quarkus.http.host` and `quarkus.http.port`, from `carbonio.service.host` and `carbonio.service.port`;
- `quarkus.thread-pool.max-threads`, `quarkus.thread-pool.queue-size`, `quarkus.http.limits.max-connections` and `quarkus.http.idle-timeout`, from the Consul KV keys `carbonio-user-management/server/*` when set;
- when the database extension is installed, `quarkus.datasource.db-kind`, `jdbc.url`, `username` and `password` are always derived; the pool keys (`jdbc.min-size`, `jdbc.max-size`, `jdbc.max-lifetime`, `jdbc.idle-removal-interval`, `jdbc.leak-detection-interval`, `jdbc.foreground-validation-interval`) only when the matching Consul KV `db-pool-*` keys are set.

#### Logging

| Key | Default | If not set | Description |
| --- | ------- | ---------- | ----------- |
| `quarkus.log.level` | `INFO` |  | Root log level: OFF, FATAL, ERROR, WARN, INFO, DEBUG, TRACE or ALL |
| `quarkus.log.category."<logger>".level` | *(not set)* | Quarkus default | Level of one logger and its children. Example: quarkus.log.category."com.zextras".level=DEBUG |
| `quarkus.log.console.format` | `%d{yyyy-MM-dd HH:mm:ss,SSS} %-5p [%c] (%t) %s%e%n` |  | Format of the lines written to stdout (journald); %d{...} sets the date and time |
| `quarkus.log.file.enabled` | `false` |  | Also write the log to a file |
| `quarkus.log.file.path` | `quarkus.log` |  | Log file path, relative to the working directory of the service unless absolute |
| `quarkus.log.file.rotation.max-file-size` | `10M` |  | Size at which the log file is rotated |
| `quarkus.log.file.rotation.max-backup-index` | `5` |  | Number of rotated log files kept |

`quarkus.log.min-level` is a build-time property (`DEBUG`): levels below it are compiled out, so enabling lower levels needs a rebuild.

Logs go to stdout and are collected by journald: `journalctl -u carbonio-user-management`.

To set logging through environment variables instead, create a separately named systemd drop-in, `/etc/systemd/system/carbonio-user-management.service.d/90-logging.conf`:

```ini
[Service]
Environment=QUARKUS_LOG_LEVEL=DEBUG
```

Write every `%` as `%%`, then run `systemctl daemon-reload` and restart the service. Do not use `override.conf`: `--setup` rewrites it with the Consul token.

## Application Config

Overridable by Consul KV

| Key | Default | If not set | Description |
| --- | ------- | ---------- | ----------- |
| `carbonio-user-management/cache/userinfo-ttl` | `43200` |  |  |
| `carbonio-user-management/cache/usermyself-ttl` | *(not set)* | Uses remaining token validity time |  |
| `carbonio-user-management/server/idle-timeout` | *(not set)* | Quarkus default: 30 minutes | Idle HTTP connection timeout, in seconds |
| `carbonio-user-management/server/max-connections` | *(not set)* | Quarkus default: no limit | Max concurrent HTTP connections accepted by the server |
| `carbonio-user-management/server/max-threads` | *(not set)* | Quarkus default: max(8 x CPUs, 200) | Max threads of the Quarkus worker pool that runs blocking HTTP endpoints and GraphQL; service-specific pools are not affected |
| `carbonio-user-management/server/queue-size` | *(not set)* | Quarkus default: unbounded | Max requests queued waiting for a Quarkus worker thread; service-specific pools are not affected |

