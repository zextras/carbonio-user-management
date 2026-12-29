# Metrics

Scraped from `GET /internal/metrics`, published to Prometheus by the sidecar `expose` path on port
21503 (Consul meta `prom_port`, tag `prometheus-exporter`). The `carbonio-proxy` intention denies
`/internal`, so the endpoint is not reachable through the public proxy. Every series carries
`service="carbonio-user-management"`.

User management has no database, so there are no `carbonio_usage_*` gauges. The meters below are
in-memory, start at 0 on every boot and every series exists from startup. They are per instance: sum
them across instances with `sum(increase(<metric>[$__range]))`.

## Mailbox calls

| Metric | Labels | Meaning |
| ------ | ------ | ------- |
| `carbonio_user_management_mailbox_calls_seconds_*` (count, sum, max, buckets) | `operation`, `outcome` | Calls to the mailbox internal API. `operation`: `myself`, `id`, `email`, `batch`. `outcome`: `success`; `rejected` (mailbox answered with an error status, for example 401 for an invalid token or 404 for an unknown account); `io_error` (mailbox unreachable or the connection failed); `timeout` (no answer within 60 s). A call that fails in another way is not recorded here and shows up in the unexpected exceptions counter |

Only calls that really reach mailbox are timed: cache hits and lookups coalesced into an in-flight
call are not. The `batch` operation is one call for all ids that missed the cache; when it fails, the
individual lookups that follow are recorded as `id` calls.

User management answers 401 to `/myself` both when mailbox rejects the token and when mailbox is
down or too slow, so use this timer to tell them apart: `myself` with `rejected` is an invalid or
expired token, `io_error` or `timeout` is a mailbox problem.

## Cache lookups

| Metric | Labels | Meaning |
| ------ | ------ | ------- |
| `carbonio_user_management_cache_lookups_total` | `operation`, `result` | Lookups in the in-process caches. `operation`: `myself`, `id`, `email`, `batch` (counted per requested id). `result`: `hit` (answered from the cache), `miss` (the cache had no entry, mailbox is asked), `bypass` (only `myself`, `bypassCache=true`: the cache is not read and mailbox is always asked) |

The miss ratio is the load that user management passes to mailbox. A disabled cache (TTL 0) shows
every lookup as a miss.

## Unexpected exceptions

| Metric | Labels | Meaning |
| ------ | ------ | ------- |
| `carbonio_unexpected_exceptions_total` | `api` (`rest`), `call`, `exception` | Exceptions no resource handled, turned into a plain 500 by the generic REST exception mapper. `call` is `<METHOD> <route template>`, the same template as the `uri` label of `http_server_requests_seconds_*` (for example `GET /internal/users/id/{userId}`); `UNKNOWN` when the route is unknown. `exception` is the simple class name of the exception that reached the mapper, after a one-level unwrap of its cause. The stack is logged at ERROR; message and stack are never exported. A series appears at its first occurrence (it is not created at startup) |

`WebApplicationException` keeps its own response and is not counted, so an unknown route (404) or a
wrong method (405) are not counted. The more specific built-in mappers (request validation, JSON
parsing) still win over the generic one and keep their status. Mailbox failures are handled by the
service and answered as 401 or 404: they are visible in the mailbox calls timer, not here.

## Library metrics

- HTTP server: `http_server_requests_seconds_*` by `method`, `uri` (route template), `status`,
  `outcome`: requests, errors and latency per endpoint (`/internal/users/myself`,
  `/internal/users/id/{userId}`, `/internal/users/email/{email}`, `/internal/users`).
- Process and JVM: the Quarkus JVM and system binders and `process_resident_memory_bytes`. User
  management runs on the JVM, so GC, buffer and compilation series are present.

## OpenTelemetry

The metrics extension also publishes the meters above, except `jvm.*`, `process.*`, `system.*` and
the HTTP meters, to the Quarkus OpenTelemetry instance. They reach OTLP when the SDK is enabled
(`quarkus.otel.sdk.disabled=false`); it is disabled by default.
