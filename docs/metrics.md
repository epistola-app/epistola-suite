# Metrics & Observability

How Epistola exposes operational metrics for fleet monitoring, and how to wire
your own OpenTelemetry pipeline.

> **TL;DR** — Every meter is stamped with five identity tags
> (`service`, `instance`, `installation_id`, `environment`, `version`) so metrics
> from many remote instances stay distinguishable in one backend. Metrics are
> **operational telemetry** — they are collected install-wide, not toggled per
> tenant. The only per-tenant dimension is a bounded `tenant` tag on the two
> document-generation business meters, for the operator's own attribution.
> Exports: scrape `/actuator/prometheus`, or attach an OpenTelemetry Java agent
> (bring-your-own — the app's own OTLP export stays off so the agent owns that
> leg with no double export). Forwarding to the **Epistola support service** is a
> separate leg that runs only while Epistola grants the installation `telemetry` —
> see [Support service leg](#support-service-leg).

## Identity tags (on every meter)

A single `MeterFilter` (`MetricsConfig.commonMetricTags`) stamps every meter, on
every registry (Prometheus scrape and OTLP push alike), with:

| Tag               | Source                              | Notes                                             |
| ----------------- | ----------------------------------- | ------------------------------------------------- |
| `service`         | constant `epistola-suite`           | Distinguishes the suite from other services.      |
| `instance`        | [`NodeIdentity`](#node-identity)    | Per-process node id — the per-pod partition key.  |
| `installation_id` | `app_metadata` installation UUID    | Stable for the database lifetime; shared by pods. |
| `environment`     | `epistola.installation.environment` | e.g. `production`, `staging`.                     |
| `version`         | build version (`BuildProperties`)   | Running build; `dev` when unbuilt.                |

These are resolved **once at startup** and are invariant by design — a metrics
backend keys a time series by its tag set, so a stable value is correct (a
genuine identity change is picked up on the next restart).

### Node identity

`NodeIdentity` resolves a per-process id from the first non-blank of:
`epistola.node-id` → `EPISTOLA_NODE_ID` → `HOSTNAME` → `POD_NAME` → local
hostname → `"unknown"`. In Kubernetes the pod name supplies it automatically —
no per-pod configuration needed.

## Metric catalogue

Custom application meters (in addition to the standard Spring Boot / JVM /
`http.server.requests` meters):

### Document generation

| Meter                                     | Type                | Tags                                    |
| ----------------------------------------- | ------------------- | --------------------------------------- |
| `epistola.generation.document.duration`   | Timer (histogram)   | `tenant`, `outcome`, `template`, `path` |
| `epistola.generation.document.size.bytes` | DistributionSummary | `tenant`, `template`                    |
| `epistola.generation.queue.depth`         | Gauge               | —                                       |
| `epistola.generation.queue.wait`          | Timer (histogram)   | —                                       |

Time accounting for a request: `queue.wait` is the **waiting** bucket (created →
claimed, i.e. time spent PENDING before a node picked it up), `jobs.duration` /
`document.duration` are the **generation** bucket, and `jobs.drain.batches`
(below) is the **busy vs no-jobs** signal — all recorded from in-memory state, no
DB query required.

`epistola.generation.document.*` are the **only** meters carrying a `tenant`
tag — see [Per-tenant tagging](#per-tenant-tagging).

### Collect

| Meter                               | Type    | Tags                                                          |
| ----------------------------------- | ------- | ------------------------------------------------------------- |
| `epistola.collect.inflight.wait`    | Timer   | `outcome` (`settled` \| `timed_out`)                          |
| `epistola.collect.deliveries`       | Counter | `outcome` (`new` \| `again`)                                  |
| `epistola.collect.acknowledgements` | Counter | `outcome` (`applied` \| `partial` \| `repeated` \| `unknown`) |

Polls that found results still being emitted and waited for them before delivering: the count is
how many, the time how long; `timed_out` counts the polls that gave up after two seconds and
delivered nothing (the next poll retries). See [`docs/collect.md`](collect.md#what-to-watch).

### Font cache

The renderer's parsed-font cache, per node; see [fonts](fonts.md) for what it holds and why.

| Meter                                            | Type            | Tags                      |
| ------------------------------------------------ | --------------- | ------------------------- |
| `epistola.generation.font_cache.size.bytes`      | Gauge           | —                         |
| `epistola.generation.font_cache.faces`           | Gauge           | —                         |
| `epistola.generation.font_cache.protected.bytes` | Gauge           | —                         |
| `epistola.generation.font_cache.protected.faces` | Gauge           | —                         |
| `epistola.generation.font_cache.max.bytes`       | Gauge           | —                         |
| `epistola.generation.font_cache.max.faces`       | Gauge           | —                         |
| `epistola.generation.font_cache.requests`        | FunctionCounter | `result` (`hit`/`miss`)   |
| `epistola.generation.font_cache.promotions`      | FunctionCounter | —                         |
| `epistola.generation.font_cache.evictions`       | FunctionCounter | `limit` (`bytes`/`faces`) |

`size.bytes` is the estimated heap the cached faces hold (what parsing them allocated); compare it
and `faces` with the configured `max.*` limits. `protected.*` is the part more than one render has
used, which eviction takes last; `promotions` counts faces moving there. A falling hit rate with evictions under
`limit="bytes"` asks for a larger `epistola.generation.font-cache.max-size`; under `limit="faces"`,
for a larger `max-faces`. With the cache turned off (`max-faces: 0`) nothing is counted.

### Jobs / batch processing

| Meter                           | Type              | Tags                        |
| ------------------------------- | ----------------- | --------------------------- |
| `epistola.jobs.duration`        | Timer (histogram) | `outcome`                   |
| `epistola.jobs.claimed.total`   | Counter           | —                           |
| `epistola.jobs.completed.total` | Counter           | —                           |
| `epistola.jobs.failed.total`    | Counter           | —                           |
| `epistola.jobs.drain.batches`   | Counter           | `outcome` (`found`/`empty`) |
| `epistola.jobs.active`          | Gauge             | —                           |

### Database-pressure protection

| Meter                                                   | Type    | Tags      |
| ------------------------------------------------------- | ------- | --------- |
| `epistola.database.statement.duration`                  | Timer   | `outcome` |
| `epistola.generation.concurrency.effective`             | Gauge   | —         |
| `epistola.generation.database_pressure.state`           | Gauge   | —         |
| `epistola.generation.database_pressure.throttled.total` | Counter | —         |
| `epistola.generation.database_pressure.paused.total`    | Counter | —         |

`epistola.database.statement.duration` measures JDBI execution round trips only;
it never includes SQL text or parameters. The pressure controller combines its
rolling p95 with Hikari pool waiters. State values are `0=normal`, `1=throttled`,
`2=paused`, and `3=recovering`. Throttling limits only **new** render-job claims;
in-flight documents finish normally. A cancellation/timeout/connectivity failure
pauses admissions until the database has had a sustained healthy recovery period.

### Storage

| Meter                                 | Type                | Tags                              |
| ------------------------------------- | ------------------- | --------------------------------- |
| `epistola.storage.operation.duration` | Timer (histogram)   | `operation`, `outcome`, `backend` |
| `epistola.storage.put.bytes`          | DistributionSummary | `backend`                         |
| `epistola.storage.orphaned_blobs`     | Gauge               | `namespace`                       |
| `epistola.storage.orphaned_contents`  | Gauge               |                                   |

`epistola.storage.orphaned_blobs{namespace=asset}` is the count of `asset_content`
blobs nothing holds, past the grace period, after the content collector's last run — a
persistently non-zero value means the collector is not keeping up (or has regressed). See [`docs/storage.md`](storage.md).

`epistola.storage.orphaned_contents` is the count of `resource_contents` nothing points at any
more, past the collector's grace period, after the content collector's last run: zero when it did
its job. See [`docs/storage.md`](storage.md#the-content-collector).

### Mediator (CQRS)

| Meter                                | Type              | Tags                 |
| ------------------------------------ | ----------------- | -------------------- |
| `epistola.mediator.command.duration` | Timer (histogram) | `command`, `outcome` |
| `epistola.mediator.query.duration`   | Timer (histogram) | `query`, `outcome`   |

### Scheduled tasks & event log

| Meter                                | Type    | Tags              |
| ------------------------------------ | ------- | ----------------- |
| `epistola.scheduled.task.duration`   | Timer   | `task`, `outcome` |
| `epistola.eventlog.persist.duration` | Timer   | `outcome`         |
| `epistola.eventlog.persist.failures` | Counter | —                 |

### API security

| Meter                        | Type    | Tags     |
| ---------------------------- | ------- | -------- |
| `epistola.api.auth.attempts` | Counter | `result` |

### Catalogs

| Meter                              | Type    | Tags                                                                                                                                             |
| ---------------------------------- | ------- | ------------------------------------------------------------------------------------------------------------------------------------------------ |
| `epistola.catalog.releases`        | Counter | `via` (`released`, `upload`, `api`, `registry`, `exchange`, `source`, `bundled`, `upgrade-1x`)                                                   |
| `epistola.catalog.upstream.checks` | Counter | `outcome` (`ok`, or the failure recorded: `unreachable`, `not_found`, `unauthorized`, `schema_too_new`, `withdrawn`, `paused`, `protocol_error`) |

`releases{via}` counts every release that came to be in a tenant, cut here (`released`) or
received, once its transaction commits (the channels of `ReleaseChannel`). `upstream.checks{outcome}` counts each check of a subscribed catalog's source, by
the background worker or the "check for updates" button.

What the command timers already count is not repeated here. Read it from
`epistola.mediator.command.duration{command=…}`, whose count is the number of dispatches and whose
`outcome` says how they ended:

| To see               | `command`                                |
| -------------------- | ---------------------------------------- |
| Releases cut         | `ReleaseCatalogDraft`                    |
| Installs and imports | `ImportCatalogZip`, `InstallFromCatalog` |
| Deployments          | `DeployCatalogRelease`                   |
| Quality runs         | `RunQualityChecks`                       |

The nightly content collector is `epistola.scheduled.task.duration{task=…}`, with its two orphan
gauges under Storage.

### Catalog publication (Exchange)

Only present when `epistola.exchange.enabled=true`.

| Meter                                       | Type    | Tags              |
| ------------------------------------------- | ------- | ----------------- |
| `epistola.exchange.publication.submissions` | Counter | `outcome`, `call` |
| `epistola.exchange.credential.refresh`      | Counter | `outcome`         |

`submissions{outcome}` counts round-trips that produced a decision (`accepted`,
`rejected`, `failed`, `submitted`) plus `error` for attempts that never reached
one. `call` says which kind of round-trip it was: `submit` for sending a release,
`poll` for asking about one Exchange already took. The split matters because one
submission is followed by as many polls as its decision takes, so the sum over
`call` is the request rate while `call="submit"` alone is the publication rate.
`credential.refresh{outcome}` is `renewed`, `rejected` (the tenant must
reauthorize) or `error`.

Publication is asynchronous and default-off, so nothing tells an operator it has
stopped working: a tenant whose credentials lapsed simply stops publishing. The
installation gauges below — particularly the queue age — are the signal for that.

### Installation-wide gauges

Published by a single leader replica (advisory-lock elected); non-leaders
withhold the value (NaN, omitted from export). The `instance` tag is **stripped**
(`MetricsConfig.stripInstanceFromInstallationGauges`) so the series stays stable
keyed by `installation_id` as leadership moves.

`epistola.installation.{tenants,templates,themes,catalogs,stencils,fonts,environments}`
— one Gauge each, no per-instance/per-tenant tags (they are install-wide
aggregates).

Catalog publication adds four more, published the same way (own advisory lock,
only when `epistola.exchange.enabled=true`):

| Meter                                                                  | Type  | Tags     |
| ---------------------------------------------------------------------- | ----- | -------- |
| `epistola.installation.exchange_publications`                          | Gauge | `status` |
| `epistola.installation.exchange_connections`                           | Gauge | `status` |
| `epistola.installation.exchange_publication_oldest_active_age_seconds` | Gauge | —        |
| `epistola.installation.exchange_publication_retained_archive_bytes`    | Gauge | —        |

`exchange_publications{status}` and `exchange_connections{status}` use the
lifecycle names (`waiting_setup`, `ready`, `submitted`, `retry`, `accepted`,
`rejected`, `failed`; `pending`, `active`, `reauthorization_required`,
`blocked`). Cardinality is bounded and there is no `tenant` tag.

**The one to alert on is `exchange_publication_oldest_active_age_seconds`.**
Counts tell you how much work exists; the age tells you whether any of it is
stuck. A queued release normally reaches a terminal state in seconds, so a value
that keeps climbing means enrollment lapsed, a namespace is unavailable, or the
tenant feature was switched off with work outstanding. It is measured by the
database clock and is `0` when nothing is outstanding.

`exchange_publication_retained_archive_bytes` is the second one worth watching.
A publication holds the exact release ZIP until Exchange decides, and a `FAILED`
one keeps it so an administrator can retry — so the bytes are bounded by how
promptly failures are dealt with, not by anything the worker does. A total that
only grows means publications are failing and nobody is withdrawing or retrying
them.

## Per-tenant tagging

Only `epistola.generation.document.duration` and
`epistola.generation.document.size.bytes` carry a `tenant` tag (the tenant key of
the generation request). This lets an operator attribute generation
load / latency / failures per tenant. Cardinality is bounded by
`tenants × templates`.

Deliberately **not** tagged per tenant: the mediator, storage, jobs and
scheduled-task meters. Tagging those would multiply cardinality
(tenants × command-types × outcome × histogram buckets) for little
fleet-monitoring value — cardinality, not request rate, is the dominant TSDB
cost.

> **Why no per-tenant on/off toggle?** Metrics are operational telemetry the
> operator needs to run the fleet; a per-tenant kill switch would only create
> monitoring blind spots. The original "disable metrics per tenant" idea was
> really about _not forwarding a tenant's data to the Epistola support service_ — a
> data-residency concern that travels with the [support service leg](#support-service-leg)
> (and is more naturally per-installation, or solved by stripping the `tenant`
> tag before forwarding). Support requests, by contrast, _are_ per-tenant toggleable
> because they forward user-submitted content — see
> [feature-toggles.md](feature-toggles.md).

## Exporting metrics

### Prometheus scrape

Scrape `/actuator/prometheus` on the management port, `4040`. The actuator serves there in every
profile and never on the application port, so an ingress in front of the application never
publishes metrics (they carry tenant and template keys); set `MANAGEMENT_SERVER_PORT` to move it.
Probes stay on the application port at `/livez` and `/readyz`. The Helm chart adds the scrape
annotations, on `4040` unless a port is given:

```yaml
observability:
  prometheus:
    enabled: true
    port: 4040
    path: /actuator/prometheus
```

### Bring-your-own OpenTelemetry agent

The app does **not** push OTLP by default — `management.otlp.metrics.export` is
off unless you set an endpoint. Attach the OpenTelemetry Java agent (e.g. via
`JAVA_TOOL_OPTIONS=-javaagent:/path/opentelemetry-javaagent.jar`) and it owns the
OTLP leg with **no double export**.

Enable the chart's agent-friendliness block so the agent inherits a stable
identity consistent with `NodeIdentity` and the common metric tags:

```yaml
observability:
  otelAgent:
    enabled: true
    serviceName: epistola-suite
    serviceNamespace: acme # optional
    deploymentEnvironment: production # falls back to support.installation.environment
    resourceAttributes: {} # extra key=value attributes
```

This injects:

- `POD_NAME` (downward API `metadata.name`)
- `OTEL_SERVICE_NAME`
- `OTEL_RESOURCE_ATTRIBUTES=service.instance.id=$(POD_NAME),service.namespace=…,deployment.environment=…`

so `service.instance.id` matches the suite's own `instance` tag (pod name).

> **Recent agent required.** Use a current OpenTelemetry Java agent — older
> agents do not instrument virtual threads (JDK 25 / Loom) correctly and can
> pin carriers. Prefer the latest stable release.

To export OTLP **from the app itself** instead (no agent), point it at a
collector — this turns on the autoconfigured Micrometer OTLP registry:

```yaml
observability:
  otlpEndpoint: "http://otel-collector:4318"
```

Do not enable both the agent and `otlpEndpoint` for metrics, or you double-export.

### Dashboards & alerts

Grafana dashboards (Overview, Generation, Infrastructure, Mediator, API Security)
and alert rules ship in the **separate `epistola-grafana` chart** as
grafana-operator custom resources — not the app chart, which stays independent of
grafana-operator. Install it alongside the app chart on clusters running
grafana-operator:

```yaml
# epistola-grafana values
grafana:
  enabled: true
  instanceSelector: { matchLabels: { dashboards: grafana } }
  datasourceUid: "Prometheus" # UID of the datasource the panels/alerts query
  folder:
    title: "Epistola"
    uid: "" # blank → pinned to the release fullname (stable, immutable-safe)
```

Dashboards and alerts anchor to a `GrafanaFolder` by a **pinned `folderUID`**.
This matters because `GrafanaAlertRuleGroup.spec.folderRef`/`folderUID` are
**immutable** in the operator's CRD — a UID that is stable by construction means
the folder anchor never needs to change, so upgrades never hit the immutability
wall (and the display `title` can still be renamed freely).

## Support service leg

When the installation is connected to the **Epistola support service**
([`support-protocol.md`](support-protocol.md)), `modules/epistola-support-telemetry`
pushes every application meter to it. It is the suite's own, isolated leg: separate from a
bring-your-own agent and from Spring Boot's `management.otlp.metrics.export`, which keep
working beside it and never see the support token. [ADR 0050](adr/0050-support-connection.md) §8 records
why it is OTLP/HTTP, installation-wide and gated by the granted scope.

- **Transport.** OTLP/HTTP, binary protobuf, gzip: `POST {epistola_otlp_endpoint}/v1/metrics`,
  every `epistola.support.telemetry.metric-step` (default 60 s), with **delta** temporality.
  `Authorization: Bearer` carries the token the node already holds; a rotated token is used
  from the next publish on.
- **Gate.** Each publish is sent only while Epistola grants the `telemetry` scope and the node
  knows the endpoint and holds a token; otherwise that step is dropped. A grant or a withdrawal
  takes effect without a restart, and with delta temporality nothing builds up meanwhile.
- **What is sent.** Every meter of the app (the JVM, HTTP, database pool and `epistola.*`
  meters), with the resource attributes `service.name`, `service.instance.id` (the node id),
  `service.version`, `deployment.environment` and `epistola.installation.id`. These come from the
  suite, never from the customer's `OTEL_*` environment. The per-tenant `tenant` tag is
  **stripped** by default (`strip-tenant-tag-from-metrics`), and the `template` tag always,
  before aggregation; Prometheus and Boot's own OTLP export keep both. Boot's `management.metrics.*` filters and histogram settings do not apply to
  this leg.
- **Wiring.** The registry is a `SupportTelemetryMeterRegistry`, a composite around a private
  `OtlpMeterRegistry`, so it joins Boot's primary composite and receives every app meter. It
  never exposes a bean of type `OtlpMeterRegistry`, `OtlpMetricsSender` or `OtlpConfig`: any of
  those would switch off Boot's own OTLP export.
- **Switches.** `epistola.support.telemetry.enabled` (default `true`, Helm
  `support.telemetry.enabled`) and `epistola.support.telemetry.metrics` (default `true`). They
  default to on because nothing is sent unless Epistola granted `telemetry`; set either to
  `false` to opt out locally whatever Epistola grants.
