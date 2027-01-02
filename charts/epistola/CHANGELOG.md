# Epistola Helm Chart Changelog

## [Unreleased]

### Added

- **`generation.interactive.maxDataSize` sets the most data the interactive form takes back** from
  the page, on a preview and on submit (default 1MB; more is refused with 413). Needs the Epistola
  release after 2.2.2; an earlier one ignores it. Nothing to do on upgrade unless your callers
  prefill forms with more data than that. See `docs/interactive-generation.md`.

- **`features.standardTexts` sets the installation default of the standard texts toggle** (alpha):
  texts in a catalog that a template offers for its rich-text fields. Empty keeps the application
  default, off.
- **The chart is signed with cosign.** To check version X.Y.Z:
  `cosign verify ghcr.io/epistola-app/charts/epistola:X.Y.Z --certificate-oidc-issuer https://token.actions.githubusercontent.com --certificate-identity https://github.com/epistola-app/epistola-suite/.github/workflows/helm.yml@refs/tags/epistola-X.Y.Z`

## [2.1.0] - 2026-12-02

Chart 2.1.0 deploys Epistola 2.2.0 and adds settings for its render budget, for interactive
generation and for the installation defaults of the feature toggles. Back up the database before
upgrading: Epistola 2.2.0's migration cannot be rolled back, so going back to chart 2.0.0 means
restoring that backup, not `helm rollback`.

### Added

- **`generation.renderLimits.*` sets the budget of one render** (Epistola 2.2.0):
  `maxElements` (default 20000), `generationTimeout` (15s) and `previewTimeout` (5s). Empty keeps
  the application default. Raise them only for documents that need it; see `docs/generation.md`.

- **`generation.interactive.*` configures interactive generation** (alpha, Epistola 2.2.0):
  `publicBaseUrl`, without which no form is served, plus `defaultExpiry`, `maxExpiry`,
  `linkLifetime`, `sessionIdleTimeout`, `previewConcurrency` and `allowedOrigins`. Empty keeps the
  application default; see `docs/interactive-generation.md`.

- **`features.*` sets the installation default of each per-tenant feature toggle**: `supportRequests`,
  `quality`, `aiChat`, `editorWalkthrough`, `resourceRelocation`, `catalogPublishing`,
  `catalogInstalling` and `interactiveGeneration`. Empty keeps the application default; a tenant
  still overrides it under Settings → Features. `features.interactiveGeneration: true` is refused
  without `generation.interactive.publicBaseUrl`, since no form can be served without it.

### Changed

- **The chart deploys Epistola 2.2.0** (`appVersion`, was 2.0.0). An installation that pins
  `image.tag` keeps its tag.

- **`jvm.options` disables the JVM's Base64 intrinsic by default** (`-XX:-UseBASE64Intrinsics`),
  mitigating CVE-2026-114938 (Java4Shell) also for an `image.tag` from before Epistola 2.0.1, which
  starts without it. If you override `jvm.options`, add the flag yourself when you run such an
  image. Images from 2.0.1 on carry the flag themselves.

- The comment on `support.endpoint` says what an empty value means since Epistola 2.0.1: the issuer
  the product domain's discovery document names, else `https://support.{productDomain}`. Nothing
  renders differently.

## [2.0.0] - 2026-11-12

Chart 2.0.0 deploys Epistola 2.0.0. Moving from chart 1.x: back up the database, scale the release
to zero, remove a pinned 1.x `image.tag`, set the `localauth` passwords if you use that profile,
replace `support.hub.*` with `support.endpoint`, and follow the Epistola upgrade guide
(`docs/upgrades.md`, "From 1.x to 2.0"). Never `helm rollback` to a chart 1.x revision afterwards:
restore the backup instead.

### Changed

- **Breaking: a 1.x `image.tag` is refused.** Chart 2.x deploys Epistola 2.x. Chart 1.1.0 defaulted
  to app 1.4.0, so a 1.5.x installation pinned `image.tag`; kept while moving to chart 2.0, that pin
  would run 1.x under the 2.x chart's settings instead of upgrading. Rendering now fails, naming
  the tag: remove `image.tag` to deploy the chart's `appVersion`, or set a 2.x tag. To stay on 1.x,
  stay on chart 1.x.

- **After every upgrade the notes warn against `helm rollback` to a chart 1.x revision.** It starts
  Epistola 1.x on a database Epistola 2.x migrated, and 1.x, which predates the rollback guard, runs
  on it. Restore the backup taken before the upgrade instead. The notes also say to scale to zero
  before upgrading from 1.x: the upgrade does not stop 1.x pods that still run (#906).

- **Breaking: with `config.profiles` including `localauth`, set the local users' passwords.**
  From Epistola 2.0 the application refuses to start while a `localauth` user still has the password
  it ships with (`admin`, `user`), unless the `local` profile is active. Set
  `LOCAL_AUTH_ADMIN_PASSWORD` and `LOCAL_AUTH_USER_PASSWORD` in `config.env`.

- **Breaking: `support.hub.*` is removed; the support connection takes `support.endpoint`.** From Epistola 2.0 the installation connects to the Epistola support service
  over HTTPS with OAuth client credentials instead of the gRPC hub. `support.endpoint` is the
  service's URL and renders `EPISTOLA_SUPPORT_ENDPOINT`; left empty, it is
  `https://support.{productDomain}`. With `support.enabled` that connection is stored at startup when
  it is not, also after an administrator removed it. `EPISTOLA_SUPPORT_HUB_ENDPOINT` is no longer rendered, and the schema refuses `support.hub`, so a values file that still sets it fails
  instead of being ignored: delete `support.hub.endpoint`, and set `support.endpoint` only if you
  used a self-hosted hub. The schema accepts only an `https:` URL there, since plaintext is a
  local-development setting the chart does not expose. After upgrading, an installation with
  `support.enabled` registers again and shows a claim code under Platform → Epistola support to send
  to Epistola support (docs/support-protocol.md). `support.telemetry.enabled` stays, and now
  forwards to the support service while Epistola grants the `telemetry` scope, instead of to the hub.

- **Breaking: chart 2.0 deploys Epistola 2.0.** The chart major follows the app major, so an
  installation on chart 1.x stays on Epistola 1.x until it moves to chart 2.x deliberately, with the
  upgrade notes below and Epistola 2.0's. `appVersion` is chosen in `Chart.yaml` when the chart is
  released, and publishing checks that it names a released app version; it is no longer set to the
  newest app release, which let a chart patch move an installation to a new app major. Chart 2.0.0 is released with
  `appVersion` `2.0.0`.

- **The Prometheus scrape port defaults to `4040` in every profile.** From Epistola 2.0 the actuator
  (`/actuator/health`, `/actuator/info`, `/actuator/prometheus`) serves on the management port
  `4040` whatever `config.profiles` is, and no longer on the application port, so an ingress in
  front of the application port never publishes metrics. Probes stay on `/livez` and `/readyz` on
  the application port. A scrape configured explicitly for port `4000` must move to `4040`.

### Added

- **`oidc.audiences`: hold bearer tokens to Epistola's audience.** Renders
  `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_AUDIENCES` when set; a JWT on the REST API is then
  accepted only when its `aud` claim names one of them. Empty (the default) checks the issuer only,
  as before, and the application warns at startup. Recommended whenever the identity provider's
  realm serves other applications; Keycloak needs an audience mapper (docs/keycloak-setup.md).

- **`support.connections`** declares further support connections besides Epistola support, such as
  a partner's (ADR 0053): `name`, `endpoint` (https), `services` and `tokenSecret` (a Secret holding
  the token that party issued). Rendered as `EPISTOLA_SUPPORT_CONNECTIONS_<n>_*`, independent of
  `support.enabled`, so an installation can connect to its partner alone.
  Each entry may set `tenantIdentity` (`named`, `confidential`) and `telemetry` (`pseudonymised`,
  `full`); left out, the connection follows the installation's privacy settings. `escalatesTo`
  names the connection it escalates to when it asks the installation to, by its endpoint: another
  entry's, or the one `support.endpoint` is set to. An entry with `auth: register` signs in by OAuth registration
  instead (RFC 7591 dynamic client registration, then `private_key_jwt`) (no `tokenSecret`; an administrator registers on the connection's
  page), and `tenantDefaults` (`requests`, `mirror`) presets what tenants share with it, as
  `support.tenantDefaults` does for Epistola support. `support.requests.handledBy`, `support.privacy`,
  `support.usage.backlog`, `support.telemetry.enabled` and `support.mirror.enabled` now render without
  `support.enabled` too, since they apply to every support connection; `support.privacy` is the
  default privacy of every connection, which a connection's own settings override.

- **`support.usage.backlog`** sets how far back hours missed while the installation or the support
  service was down are still reported for billing once both are back, as a duration (renders
  `EPISTOLA_SUPPORT_USAGE_BACKLOG`). Empty (the default) keeps the suite's 72h.

- **`support.requests.handledBy`**: who handles new support requests until an installation
  administrator saves a choice under Platform → Support connections: `inbox` (the default: the
  installation's own support desk) or a support connection by its endpoint, rendered as
  `EPISTOLA_SUPPORT_REQUESTS_HANDLEDBY`. Set Epistola support's endpoint (`https://support.epistola.app`
  by default) to keep sending new requests to Epistola support on upgrade.

- **`support.mirror.enabled` — the switch for the catalog mirror.** From Epistola 2.0, tenants can
  share their released catalogs with Epistola for release checks once Epistola grants the `mirror`
  scope and a tenant opts in (docs/catalog-mirror.md). `support.mirror.enabled: false` (rendered as
  `EPISTOLA_SUPPORT_MIRROR_ENABLED`) turns it off for the whole installation: nothing is sent, but
  what tenants stopped sharing is still deleted at Epistola.

- **`support.tenantDefaults.requests`**: whether every tenant shares its support requests with
  Epistola support until a tenant chooses otherwise on its Support page (`share` or `no`), rendered as
  `EPISTOLA_SUPPORT_TENANT_DEFAULTS_REQUESTS`. Applied at startup only while no installation
  administrator has saved a setup, and recorded as agreed on the tenants' behalf. Empty by default.

- **`support.tenantDefaults.mirror`**: what every tenant shares with the catalog mirror until a tenant
  chooses otherwise on its Support page (`off`, `all` or `marked`), rendered as
  `EPISTOLA_SUPPORT_TENANT_DEFAULTS_MIRROR`. Applied at startup only while no installation
  administrator has saved a setup under Platform → Epistola support, and recorded as agreed on the
  tenants' behalf. Empty by default: each tenant sets itself up.

- **`support.privacy.tenantIdentity` and `support.privacy.telemetry`**: what Epistola sees of the
  tenants (`confidential`, the default, or `named`) and how much telemetry carries (`pseudonymised`,
  the default, or `full`), rendered as `EPISTOLA_SUPPORT_PRIVACY_TENANT_IDENTITY` and
  `EPISTOLA_SUPPORT_PRIVACY_TELEMETRY` when set. An installation administrator's saved settings win.

- **`support.autoRegister` — let the installation register with Epistola support on its own.** From
  Epistola 2.0, an installation with `support.enabled` registers only when an installation
  administrator presses Register under Platform → Epistola support, so nothing leaves it before
  that. `support.autoRegister: true` (rendered as `EPISTOLA_SUPPORT_AUTO_REGISTER`) lets the check
  register on its own, and register again at once when a claim code expires before Epistola linked
  the installation (the support service removes such a registration after seven days). Default
  `false`.

- **`support.services` — which support services the installation uses.** From Epistola 2.0 an
  installation uses a support service only when it is selected **and** Epistola granted it. The list
  (any of `telemetry`, `requests`, `mirror`, `usage`; rendered as `EPISTOLA_SUPPORT_SERVICES`) is the
  initial selection; once an installation administrator saves one under Platform → Epistola support,
  that selection wins and this value is ignored. Default `[]`: nothing is used until someone selects
  it. The schema lists the known names but also accepts a name it does not know, so a values file
  that still names a service Epistola retired never breaks `helm upgrade`; the suite logs such a name
  and ignores it.

- **`migration.rollbackGuard.enabled` — the off switch for the rollback guard.** From Epistola 2.0
  every app pod and migration step refuses to start on a database a newer release migrated past a
  migration that is not rollback-compatible. `false` renders
  `EPISTOLA_MIGRATION_ROLLBACKGUARD_ENABLED=false` into the app container, the migration Job and the
  init container, so the pods log what they would have refused and start. Default `true`; set it only
  for a rollback you have checked is safe, then back. Epistola 1.x ignores it.

- **`catalog.editing.enabled` — a run-only installation.** Off (`EPISTOLA_CATALOG_EDITING_ENABLED=false`),
  nobody can change a catalog in the installation: it receives releases, deploys them and rolls
  back. Typical for production when catalogs are made in a test installation. Default `true`, as
  before.

- **`generation.fontCache.maxSize` and `generation.fontCache.maxFaces` — bounds of the parsed-font
  cache.** Render `EPISTOLA_GENERATION_FONTCACHE_MAXSIZE` and `EPISTOLA_GENERATION_FONTCACHE_MAXFACES`
  when set. Empty (the default) keeps the application defaults, `384MB` and `64` faces; `maxFaces: 0`
  turns the cache off. Raise them on pods that render many distinct fonts.

### Fixed

- **An incomplete encryption keyset is refused when the chart renders.** With `encryption.enabled`,
  `encryption.keys` must name at least one key and `encryption.primaryKeyId` must be one of them;
  before, the chart rendered and the application failed at startup instead.

- **The pod disruption budget no longer counts the migration Job's pods.** They carry the
  application's selector labels, so the PDB selected them too. With `maxUnavailable`, Kubernetes
  could not scale a Job and allowed no eviction at all: a failed migration Job, which is kept, blocked
  every node drain until the next release. With the default `minAvailable: 1`, a running migration
  pod counted as available, and both application pods of a two-replica install could be evicted at
  once. The PDB now excludes pods with a `batch.kubernetes.io/job-name` or `job-name` label; the
  selector updates in place on upgrade ([#1251](https://github.com/epistola-app/epistola-suite/issues/1251)).

## [1.1.0] - 2026-10-13

Deploys Epistola 1.4.0. Adds `productDomain` and one `endpoint` per Epistola integration, `sharing`, catalog source rules, autoscaling (HPA and VPA), a pod disruption budget and a graceful render drain.

**Upgrade notes:**

- Pods now request `750m` CPU and `1536Mi` memory (was `100m` / `256Mi`); check your nodes have room.
- If catalogs or code lists are read from a mounted directory or an intranet server, set `catalog.fileRoots` or `catalog.outbound.*`.
- `support.hub.discoveryUrl` is replaced by `productDomain` / `support.hub.endpoint`.
- With the HPA enabled, the memory target now defaults to off; set `autoscaling.hpa.targetMemoryUtilizationPercentage: 80` to keep it.
- Pods roll once for the new anti-affinity and termination grace period.

### Added

- **`sharing.*` and `versionCheck.enabled` — what the installation shares with Epistola.** Render
  `EPISTOLA_SHARING_INSTALLATIONID`, `EPISTOLA_SHARING_SUITEVERSION`,
  `EPISTOLA_SHARING_USAGESTATISTICS` and `EPISTOLA_VERSIONCHECK_ENABLED`. **Everything is shared by
  default** (installation id, version, and the reserved usage statistics, which send nothing yet); set a
  value to `false` to stop sharing it. Until now the version check could only be switched off through
  `config.env`; that keeps working, because `config.env` is rendered after these and wins. Both
  blocks are in `values.schema.json`. The new `examples/no-data-to-epistola.yaml` turns everything
  off, so the installation sends no data to Epistola; its support badge then says "Support cannot be
  verified". See `docs/outbound-traffic.md`.

- **`productDomain` and one `endpoint` per integration (ADR 0030).** `productDomain` (default
  `epistola.app`, rendered as `EPISTOLA_PRODUCTDOMAIN`) is where the version check, the installation
  check, Exchange and the support hub are found; point it at another site, such as staging, and
  every one follows. Each also takes its own `endpoint`, rendered only when set:
  `versionCheck.endpoint`, `installationCheck.endpoint` (must contain `{id}`), `exchange.endpoint`
  and `support.hub.endpoint` (`host:port`, always TLS). The schema requires a host name for
  `productDomain` and absolute URLs for the endpoints.

- **`catalog.*` — where catalog and code-list sources may be read from.** Renders
  `EPISTOLA_CATALOG_OUTBOUND_ALLOWPRIVATENETWORKS` (default `false`) and, when set,
  `EPISTOLA_CATALOG_FILEROOTS` and `EPISTOLA_CATALOG_OUTBOUND_ALLOWEDHOSTS` as comma-separated
  lists. The application now refuses `file:` sources outside `catalog.fileRoots` (empty by default,
  so `file:` is off) and network sources on private addresses unless `allowPrivateNetworks` is on or
  the host is in `allowedHosts` (exact names, no wildcards). An installation that reads catalogs from
  a mounted directory or from an intranet server must set these on upgrade; mount each file root
  through `volumes` / `volumeMounts`. The schema rejects relative roots and wildcard hosts.

- **`oidc.silentLogin` — sign in without a click when the SSO session is live.** Renders
  `EPISTOLA_AUTH_OIDC_SILENTLOGIN` (default `true`): the login page first tries a silent OIDC
  sign-in (`prompt=none`), so a user already signed in at the identity provider goes straight to
  the application, and one who is not sees the normal login page. Set it to `false` for a provider
  that mishandles `prompt=none`.

- **`exchange.*` — opt-in catalog publication.** `exchange.enabled` is the deployment gate (off by
  default); `exchange.endpoint` names a private Exchange (empty: found through `productDomain`), and
  `exchange.callbackUrl` sets a browser-reachable OAuth callback. Tenant-level publication settings
  stay inert until the gate is enabled.
- **Optional demo API shared secret (`demo.sharedSecret`).** Renders
  `EPISTOLA_DEMO_SHAREDSECRET` from an existing Kubernetes Secret, for demo
  deployments whose website calls the REST API on a visitor's behalf. As with
  `oidc` and `encryption`, the chart never takes an inline value — set
  `demo.sharedSecret.existingSecret` (and optionally `secretKey`, default
  `shared-secret`) and create the Secret yourself. Nothing is rendered when it is
  left empty. The credential authenticates every `/api/**` endpoint against every
  tenant with every permission, so it is only honoured when `config.profiles`
  includes `demo`; setting it under any other profile fails the application's
  startup deliberately rather than being ignored. See
  `docs/adr/0019-demo-api-shared-secret.md`.

- **Kind smoke test.** `scripts/test-helm-chart.sh` installs the chart in a disposable Kind cluster
  with PostgreSQL and checks readiness and the HPA; pull requests that touch this chart run it.

- **`autoscaling.hpa` — the HPA settings get their own block.** `autoscaling.hpa.enabled`,
  `minReplicas`, `maxReplicas`, `targetCPUUtilizationPercentage` and
  `targetMemoryUtilizationPercentage` configure the HorizontalPodAutoscaler, alongside
  `autoscaling.vpa` for the VPA. The values schema validates both blocks.
- **`autoscaling.hpa.behavior` — calm scale-down by default.** A stopping pod drains its
  in-flight renders before re-queuing the rest, which slows each stop and repeats long renders, so the HPA now waits five
  minutes after load drops and then removes at most one pod every three minutes. Scale-up keeps
  the Kubernetes defaults. Set `autoscaling.hpa.behavior: null` for the Kubernetes defaults in
  both directions.

- **Optional Vertical Pod Autoscaler (VPA) support.** Set `autoscaling.vpa.enabled=true` to
  render a VPA targeting this release's application Deployment, without a separately maintained
  manifest or hard-coded Deployment name. It starts in recommendation-only `Off` mode and
  defaults to `RequestsOnly`, so VPA changes requests without taking ownership of the
  operator-set limits (and so the JVM heap size). `minReplicas` defaults to `2`, so the VPA never
  evicts the last running pod. The update mode (including `InPlaceOrRecreate` on Kubernetes ≥
  1.33), `controlledResources`, and the CPU/memory `minAllowed` / `maxAllowed` policy are
  configurable. An acting VPA (any mode but `Off`) that manages a resource the HPA scales on
  fails the render, because the two controllers would feed back into each other; narrow it with
  `autoscaling.vpa.controlledResources` or keep it in `Off`. The cluster must already provide the
  VPA CRD and components. VPA-controller behavior is not yet runtime-tested by Epistola; see
  `docs/deployment.md` for the recommended production setup and the staged rollout.

- **`terminationGracePeriodSeconds` — room for a graceful stop (default `60`).** The application
  now drains in-flight renders on shutdown for up to
  `epistola.generation.polling.shutdown-drain-timeout` (default 20 s) before re-queuing the rest,
  after the web server has finished its requests. The Kubernetes default of 30 s could cut that
  short, leaving unfinished documents held until stale-job recovery (10 min). Keep the value above
  web drain + render drain; raise both together. See `docs/deployment.md` → "Pod shutdown".

- **`podDisruptionBudget` — keep a pod running through voluntary disruptions.** Off by default.
  When enabled, renders a `policy/v1` PodDisruptionBudget (`minAvailable: 1` by default, or
  `maxUnavailable`) so node drains, cluster-autoscaler scale-down and VPA evictions always leave
  a pod serving. It needs at least two replicas; with one, every eviction is refused and node
  drains hang, and the install notes warn about that combination.

- **`logging.format` — first-class console format selection.** Select `plain`, `logstash`, `ecs`,
  or `gelf`; `plain` is the chart default in every environment, including production. The chart
  validates the value and renders it only on application pods; the isolated migration step retains
  its minimal plain-text output.

### Changed

- **Breaking: `support.hub.discoveryUrl` is removed.** The hub is now found through
  `productDomain`; to name it directly, use `support.hub.endpoint` (`host:port`). The schema rejects
  the old key, and the application refuses to start while the old setting is still passed through
  `config.env`, naming its replacement. Installations on the defaults need no action.

- **Resource defaults now cover the documented document-generation load
  profile.** Application pods request `750m` CPU and `1536Mi` memory and may
  use up to 3 CPU / 4Gi memory. The VPA policy has matching bounds. The HPA's
  default CPU target is therefore about `600m` per pod; its memory metric is
  off by default because retained JVM heap is not a reliable scale-down signal.
  This production profile supports about 5,000 documents per minute per node.
  The Kind fixture explicitly uses the smaller test/preview profile instead,
  which supports about 1,000 documents in two minutes.

  **Upgrade note:** the HPA memory target default moved from `80` to `0` (off). If you
  enabled the HPA in 1.0.0 and relied on the default memory target, set
  `autoscaling.hpa.targetMemoryUtilizationPercentage: 80` to keep scaling on memory.

- **Application pods prefer separate nodes (`podAntiAffinity: soft`).** The Deployment now carries
  a preferred pod anti-affinity on `kubernetes.io/hostname`, so replicas spread across nodes when
  they can and one node failure does not take them all. It never blocks scheduling. Set
  `podAntiAffinity: hard` to require separate nodes, or `none` to turn it off; an explicit
  `affinity` value replaces the preset as before. Upgrading rolls the pods once for the changed
  pod spec.

### Deprecated

- **Flat HPA keys under `autoscaling`.** `autoscaling.enabled`, `minReplicas`, `maxReplicas`,
  `targetCPUUtilizationPercentage` and `targetMemoryUtilizationPercentage` are deprecated in
  favour of the same keys under `autoscaling.hpa`, and will be removed in the next major chart
  release. Until then each flat key is still honoured and wins over its `autoscaling.hpa.*`
  counterpart, and the install notes print a deprecation warning. Move them in one step:
  setting `autoscaling.hpa.enabled=true` while any flat key is still present fails the render,
  so a leftover `autoscaling.enabled: false` cannot silently switch the HPA off.

### Fixed

- **Migration hooks no longer wait forever for a missing ServiceAccount.** The
  pre-install migration Job now uses the namespace's built-in `default` service
  account with token mounting disabled. Helm creates normal chart resources only
  after pre-install hooks, so the chart-managed application service account was
  not available when the migration Job tried to create its pod.

## [1.0.0] - 2026-07-31

### Changed

- **First stable chart release.** The chart's values and templates now follow SemVer compatibility,
  and the default application image is pinned to Epistola Suite `1.0.0` for reproducible installs
  and upgrades. Operators can continue to override `image.tag` explicitly.
- **Stable application releases stay pinned.** Chart publication now selects the newest final
  `vMAJOR.MINOR.PATCH` application tag, preventing a release-candidate tag from overriding the GA
  `appVersion` in the packaged chart.

## [0.11.0] - 2026-07-13

### Removed

- **`keycloakAdmin.*` values removed (Keycloak Admin-API group provisioning dropped).** The app no longer creates or self-heals Keycloak groups / protocol mappers on startup or tenant creation. **Upgrade note:** you can delete any `keycloakAdmin.*` block from your values — it is now inert (leaving it set is harmless; the chart ignores it). Ensure your tenant groups and the `groups` / `roles` protocol mappers **already exist in the IdP** (realm import, Terraform, or manual) — the app only reads the resulting token claims. Also drop `keycloak` from `config.profiles` (use `prod` / `demo`); OIDC login is fully configured by `oidc.*`.

### Added

- **`oidc` is now provider-neutral — configure authentik (or any OIDC provider), not just Keycloak.** New `oidc.registrationId` (default `keycloak`) parameterizes the OAuth2 registration name so the chart no longer hard-codes `KEYCLOAK` in the Spring env vars; point it at any compliant provider via `oidc.issuerUri` with no Spring profile required. The chart is now self-sufficient — it emits the OAuth2 `oidc.scope` (default `openid,profile,email`) so login works without the `keycloak` profile (add your provider's roles/groups scope here, e.g. authentik's scope-mapping name). Added `oidc.autoProvision` (default `true`, supplied explicitly so behaviour no longer depends on the Keycloak-only `keycloak` profile), `oidc.ssoButtonLabel` (customise the login button, e.g. "Sign in with authentik"), and `oidc.userNameAttribute`. `values.schema.json` now validates the `oidc` block (alphanumeric `registrationId`; `existingSecret` + `issuerUri` required when enabled). Existing Keycloak values are unchanged — `registrationId` defaults to `keycloak`. See [`docs/authentik-setup.md`](../../docs/authentik-setup.md).

## [0.10.0] - 2026-07-05

### Removed

- **BREAKING: Grafana dashboards + alerts moved to the new `epistola-grafana` chart.** The grafana-operator custom resources (5 `GrafanaDashboard` + `GrafanaAlertRuleGroup` + `GrafanaFolder`) and the `observability.grafana.*` values are gone from this chart — an application chart should not couple its render to grafana-operator's CRDs. Install `epistola-grafana` alongside this chart on clusters running grafana-operator, and set the (renamed, top-level) `grafana.*` values there. `observability.prometheus` (scrape annotations) and `observability.otelAgent` stay here. This also **resolves the 0.9.0 upgrade failure** for grafana users: 0.9.0 tried to change the alert's immutable `spec.folderRef` in place (`Value is immutable`); with the CRs removed here they are pruned, not patched, and recreated cleanly by the new chart — which anchors dashboards and alerts to a **pinned folder UID** (`folderUID`) so the immutable field is stable by construction.

## [0.9.0] - 2026-07-05

### Changed (breaking)

- **BREAKING: renamed value keys for consistency.** `database.cnpgExisting.secretName` → `database.cnpgExisting.existingSecret`; `migration.credentials.passwordKey` → `migration.credentials.secretKey` (one name for "existing Secret" / "key within it" across the `database` and `migration` blocks); `observability.grafana.datasourceName` → `observability.grafana.datasourceUid` (it is the datasource *uid*, not a display name). Update your values accordingly.

### Removed

- **BREAKING: inline secret values removed — secrets must come from a Kubernetes Secret.** `oidc.clientSecret`, `keycloakAdmin.clientSecret`, and `encryption.keys[].material` are gone; use `oidc.existingSecret`, `keycloakAdmin.existingSecret`, and `encryption.keys[].existingSecret` (all now `required` when the feature is enabled). Previously an inline value rendered as a **plaintext env var** in the Deployment (and was stored in the Helm release Secret) — the chart now never places secret material in the pod spec, values.yaml, or the release. CA certs (`extraCaCerts.certs`) are unaffected — they are public, not secret. (App-level `epistola.encryption.keys[].material` still exists for local/dev config; only the chart drops the inline path.)
- **BREAKING: `database.cnpgExisting.username` (+ its `existingSecret` / `passwordKey`) removed.** The knob was meant to run the app as a restricted role on a CNPG cluster (two-role setup), but it was silently broken: `cnpgExisting` builds the datasource URL from CNPG's `-app` secret `jdbc-uri`, which **embeds the owner's `user=`/`password=`**, and pgjdbc lets URL credentials override the explicit `SPRING_DATASOURCE_USERNAME` — so the app connected as the **owner** (full DDL) regardless, defeating the split. **For a two-role setup on CNPG, use `database.type=external`** pointed at the cluster's `-rw` service: `external` builds a credentials-free URL, so the restricted app role actually takes effect (this is the validated path). `cnpgExisting` is now single-role only (app = owner). Setting `migration.credentials` together with `cnpgExisting` now **fails the render** with a pointer to `external` (that combination had the same `jdbc-uri` flaw and no valid use — a single-role app is already the owner). See the rewritten two-role recipe in [`docs/deployment.md`](../../docs/deployment.md).

### Added

- **`values.schema.json`** — validates the datasource/migration wiring at render time: `database.type` (`none`/`external`/`cnpgExisting`) and `migration.mode` (`job`/`initContainer`/`embedded`) enums, and requires `database.external.host` + `existingSecret` when `database.type=external`. Catches typos (e.g. the removed `cnpg` type) with a clear message before templating.

### Changed

- **`serviceAccount.automount` now defaults to `false`.** The app makes no Kubernetes API calls, so its pods no longer auto-mount a ServiceAccount token. Set `true` if you add something that needs API access.
- **`database.type=external` now fails the render when `database.external.host` is empty** (mirroring the existing password guard), instead of emitting a broken `jdbc:postgresql://:5432/…` URL that only failed at pod startup.
- Moved the `datasource.hikari` pool-tuning block adjacent to `database` in `values.yaml` so all database config is contiguous (no key change).
- **`observability.prometheus.port` now derives from `config.profiles`** (default blank): the scrape target follows the actuator — `4040` under the `prod` profile, `4000` without — so the two can no longer silently disagree. Set an explicit port to override.

### Fixed

- **The migration Job's pod now carries the full label set + `podLabels`/`podAnnotations`** (previously only selector labels). This is the pod that opens the database connection, so it needs the same service-mesh / NetworkPolicy / egress hooks the app pods get — otherwise a policy keyed on `podLabels` would silently exclude it and the pre-upgrade migration could fail to reach the DB.
- **Grafana alerts now reconcile into the intended folder.** `GrafanaAlertRuleGroup.folderRef` was fed the folder *title* (`observability.grafana.folder`), but `folderRef` must name a `GrafanaFolder` CR. Added a `GrafanaFolder` template (gated by `observability.grafana.enabled`); the alert group now references it by name, co-located with the dashboards.
- Removed a dead `datasource` template variable from all five dashboards — panels reference the datasource uid directly, so the picker did nothing.

### Internal

- DB/migration credential helpers de-duplicated: a shared `epistola.database.externalUrl` helper, `epistola.database.effectiveType` now centralizes supported-type validation, and the dead `cnpgExisting` branch left by the `cnpgExisting.username` removal is gone. No behavior change.
- Documented the grafana-operator CRD prerequisite for `observability.grafana.enabled`.

## [0.8.0] - 2026-07-04

### Added

- **`database.cnpgExisting.username` — connect the app as a restricted role on a CNPG database.** For the secure two-role setup on CloudNativePG: the cluster **owner** runs migrations (holds DDL) and the **app** connects as a separate DML-only role. Set `database.cnpgExisting.username` (+ `existingSecret` / `passwordKey`) and only the **app pods** use that role; the database URL/host still come from the cluster's `-app` secret, and the **migration step keeps using the owner** by default (no `migration.credentials` needed). Empty (default) → app uses the owner, single-role, unchanged. Provision the app role on the cluster via `spec.managed.roles` with its grants — see the CNPG two-role recipe in `docs/deployment.md`. (Complements `migration.credentials`, which does the same on the migration side for `external` databases.)
- **`migration.credentials` — run the migration step as a separate database role.** Set `migration.credentials.username` (+ `existingSecret` / `passwordKey`) to point the migration Job / init container at the DDL-holding migration role, while the app pods keep using `database.*`. This lets the app's own role run with **no DDL privileges** — the app performs partition maintenance only via SECURITY DEFINER functions (see [#438](https://github.com/epistola-app/epistola-suite/issues/438) and `docs/deployment.md`). The database URL is shared (same host/db); only the username/password differ. Empty (default) → the migration step reuses the app credentials, so existing single-role deployments are unchanged.
- **`logging.level` / `logging.appLevel` — first-class log-level controls.** `logging.level` (default empty) sets the root logger via `LOGGING_LEVEL_ROOT`; `logging.appLevel` (default empty) sets the application's own `app.epistola` packages via `LOGGING_LEVEL_APP_EPISTOLA` (e.g. `DEBUG` to trace app behaviour without making every library verbose). Both blank → the app's built-in defaults apply and no env is injected. Rendered on the **app Deployment only** — the migration step keeps its own minimal logging. For any other logger, set the corresponding `LOGGING_LEVEL_<LOGGER>` env var via `config.env`. Replaces the previous need to hand-write `LOGGING_LEVEL_ROOT` under `config.env`.
- **`datasource.hikari` — connection-pool sizing and app-side socket timeout.** `datasource.hikari.maximumPoolSize` (default `20`) sets the per-replica pool size, rendered as `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE` and pinned to `MINIMUM_IDLE` (fixed-size pool). `datasource.hikari.socketTimeoutSeconds` (default `30`) sets the app's pgjdbc `socketTimeout` so a wedged read (post DB-failover / network blip) self-heals instead of pinning the pool. The base liveness settings (`keepalive-time`, `max-lifetime`, leak detection, `tcpKeepAlive`) ship in the app's `application.yaml` and apply by default. **Capacity note:** each replica owns its own pool, so ensure Postgres `max_connections` exceeds `(maxReplicas × maximumPoolSize) + migration job + reserve`. Replaces the previous commented `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE` hint under `config.env`.
- **`migration.socketTimeoutSeconds` — migration-JVM socket-timeout exemption.** Default `0` (no socket timeout). The migration container shares the app's `application.yaml` but runs long DDL that can read with no socket traffic past the app's 30s `socketTimeout`; it now overrides `socketTimeout` (and disables leak detection) so long migrations aren't aborted. Migrations stay bounded by `migration.job.activeDeadlineSeconds`.

### Removed

- **BREAKING: `database.type=cnpg` (chart-managed CloudNativePG cluster) removed.** The chart no longer provisions a database — an app chart owning a stateful database couples their lifecycles and risks data loss (the rendered `Cluster` had no retention policy, so `helm uninstall` would delete it). Supported types are now `external`, `cnpgExisting`, and `none`; the chart always **consumes** a database it doesn't own. If you used `database.type=cnpg`, own the CNPG `Cluster` yourself (see the new [`examples/cnpg-cluster.yaml`](examples/cnpg-cluster.yaml)) and switch to `database.type=cnpgExisting`. Setting the removed type now fails the render with an actionable message. This also removes the `database.cnpg.*` values, the CNPG cluster template, and the `job`-mode fresh-install ordering guard (which only existed because of the chart-managed cluster).

### Added

- **`support.telemetry.enabled` — forward logs + metrics to epistola-hub.** **On by default** when `support.enabled=true` (set `false` to opt out); rendered as `EPISTOLA_SUPPORT_TELEMETRY_ENABLED` on the app Deployment. The app ships application logs and metrics to the hub over OTLP-over-gRPC, but the installation's `support-telemetry` entitlement from the hub is the real gate — nothing is shipped until the installation is entitled. The OTLP endpoint is the hub's own gRPC endpoint, derived at runtime by the support module — nothing to configure. See [`docs/adr/0006-shipping-logs-and-metrics-to-hub.md`](../../docs/adr/0006-shipping-logs-and-metrics-to-hub.md).

- **`encryption` — credential encryption-at-rest keyset.** Wires the app's AES-256-GCM credential encryption (catalog/code-list auth, hub credentials). `encryption.primaryKeyId` selects the key used for new encryptions; `encryption.keys` is the keyset (each entry an `id` plus a 32-byte base64 key, sourced from a Kubernetes Secret via `existingSecret`/`secretKey`, or inline `material` for dev). Rendered as indexed `EPISTOLA_ENCRYPTION_*` env on the **app Deployment only** (the migration Job never touches ciphertext). **Required in production:** the app's `prod` profile fails to start if `encryption.enabled=true` (the default) but no key is configured; generate one with `openssl rand -base64 32` and store it in a Secret. Multiple keys enable no-downtime rotation. See [`docs/encryption.md`](../../docs/encryption.md). Note: this configures the **encryption keyset**, not application-generated API keys — those are created at runtime per tenant and stored hashed, so there is nothing for the chart to inject.

- **`observability.otelAgent` — bring-your-own OpenTelemetry agent friendliness.** Off by default. When enabled, the chart injects `POD_NAME` (downward API `metadata.name`), `OTEL_SERVICE_NAME` (default `epistola-suite`), and `OTEL_RESOURCE_ATTRIBUTES` (`service.instance.id=$(POD_NAME)`, optional `serviceNamespace`, and `deploymentEnvironment` falling back to `support.installation.environment`, plus any extra `resourceAttributes`). An operator-attached OTel Java agent then inherits an identity consistent with the app's own `NodeIdentity` (pod name) and common metric tags. The app's own Micrometer OTLP export stays off unless `observability.otlpEndpoint` is set, so the agent owns the OTLP leg with no double export. The epistola-hub leg (commercial support tier) is configured at runtime by the support module, not here. See [`docs/metrics.md`](../../docs/metrics.md#bring-your-own-opentelemetry-agent).

### Changed

- **Health probes hit `/livez` / `/readyz` on the main port; Prometheus scrape targets the management port (4040).** In production the actuator endpoints move to a separate, cluster-internal management port (`management.server.port=4040`), so the chart no longer probes `/actuator/health/*`. Startup/liveness use `/livez`, readiness uses `/readyz` on the main `http` port (these work in every profile). A `management` containerPort (4040) is declared for in-cluster scraping but is intentionally **not** added to the Service, so it is never exposed via the Ingress. `observability.prometheus.port` now defaults to `4040` (set it to `4000` only if you run without the `prod` profile).

### Removed

- **`support.hub.nodeId` value and node-id env wiring.** Node identity must differ per pod, but a chart value lives on the Deployment and is identical for every replica — so it could never provide per-pod identity. The app now resolves node identity at runtime (`NodeIdentity`: hostname → pod name, which Kubernetes sets to the pod name), giving each replica a distinct id automatically and a meaningful `instance` metric tag out of the box. The downward-API `EPISTOLA_NODE_ID` injection and the `support.hub.nodeId` value are both gone. (The app property `epistola.support.hub.node-id` remains for rare single-instance overrides outside Kubernetes.)

## [0.6.0] - 2026-06-01

### Added

- **`extraCaCerts` — trust client-provided root CA certificates for outbound TLS.** Set `extraCaCerts.enabled=true` and supply PEM cert(s) either inline (`extraCaCerts.certs`, rendered into a Secret by the chart) or via a pre-existing Secret (`extraCaCerts.existingSecret`, keys = PEM files). The chart delivers them as a Paketo [`ca-certificates`](https://github.com/paketo-buildpacks/ca-certificates) service binding — a projected volume (a chart-managed `type` ConfigMap + the cert Secret) mounted under `SERVICE_BINDING_ROOT` — and the buildpack's launch helper merges the certs into the JVM truststore at startup, alongside the public CA bundle (certs are added, not substituted, so public-internet HTTPS keeps working). No init container, no `keytool`, no `JAVA_TOOL_OPTIONS` override; compatible with the hardened pod (`readOnlyRootFilesystem`, non-root). Use this when the suite must reach an internal Keycloak, a private catalog server, the hub, or a TLS-inspecting egress proxy signed by a private CA. See [`docs/deployment.md`](../../docs/deployment.md#trusting-a-client-root-ca-extracacerts).

## [0.5.0] - 2026-05-22

### Added

- **`migration.job.annotations`** — extra annotations merged onto the migration Job's metadata (`job` mode), with keys overriding the chart's `helm.sh/hook` defaults. Plain `helm` and Flux's helm-controller run Helm directly, so the hooks fire natively and need nothing here. When the chart is rendered to manifests and applied by a tool that ignores Helm hooks — Argo CD, or Flux's kustomize-controller — set this to that tool's hook annotation (e.g. `argocd.argoproj.io/hook: PreSync` plus `argocd.argoproj.io/hook-delete-policy: BeforeHookCreation`) so migrations still gate the app rollout.

- **`oidc.flatRolesClaimName`** — sets `EPISTOLA_AUTH_FLATROLES_CLAIMNAME`, overriding the JWT claim the app reads flat role labels (`epg_*` / `ept_*_*` / `eps_*`) from. Default empty → the app uses its own default (`roles`). Set it when integrating with a non-Keycloak IdP that emits the flat-role list under a different claim name. The same value re-points the auto-provisioned Keycloak `epistola-realm-roles` protocol mapper when `keycloakAdmin.ensureGroups=true`, so chart and Keycloak stay in sync.

## [0.4.0] - 2026-05-20

### Added

- **`migration` values block — DB migrations as a separate, explicit step.** New `migration.mode` selects how schema migrations run: `job` (default — a `pre-install`/`pre-upgrade` hook Job migrates once per release before app pods start; a failed migration fails the release with its own logs/exit code), `initContainer` (every app pod migrates via an init container before the app container starts), or `embedded` (the app runs Flyway at boot, single-process convenience). In `job`/`initContainer` modes the chart injects `EPISTOLA_MIGRATION_MODE=validate` so app pods only validate the schema and fail fast if it is behind — they never migrate at boot. The migration workload reuses the same image with `EPISTOLA_MIGRATION_MODE=migrate` (one knob: `embedded`/`migrate`/`validate`) and the same datasource credentials as the app (now emitted by a shared `epistola.databaseEnv` helper). A `wait-for-db` init container (`migration.waitImage`, default `busybox:1.36`) blocks on the database TCP port to tolerate CNPG's asynchronous provisioning; skipped for `database.type=none`. Tunables: `migration.resources`, `migration.job.backoffLimit`, `migration.job.activeDeadlineSeconds`, `migration.job.ttlSecondsAfterFinished`.

  > Behavior change: with the default `migration.mode=job`, migrations now gate the deploy. A fresh install with `database.type=cnpg` is rejected with an actionable `helm` error (the CNPG Cluster is created after Helm hooks, so the pre-install Job cannot reach it) — use `initContainer` or `embedded` for the first install; existing/`cnpgExisting`/`external` databases work with `job`.

## [0.3.0] - 2026-05-17

### Added

- **`support` / `support.installation` / `support.hub` values for the commercial-tier hub integration.** When `support.enabled=true`, the chart sets `EPISTOLA_SUPPORT_ENABLED=true`, `EPISTOLA_INSTALLATION_COMPANYNAME`, `EPISTOLA_INSTALLATION_ADMINEMAIL`, and `EPISTOLA_INSTALLATION_ENVIRONMENT` (the latter three are `required` and fail `helm install` with a clear message when missing). Optional overrides: `support.installation.name`, `support.installation.description`, `support.hub.discoveryUrl` (point at a self-hosted `.well-known` document — leave blank to use the SaaS default), `support.hub.nodeId`. Kubernetes deployments always resolve the hub via `.well-known` discovery; the direct host/port mode supported by the application (for local development and debugging) is intentionally not exposed in the chart. When `support.hub.nodeId` is blank, `EPISTOLA_NODE_ID` is sourced from the pod's `metadata.name` via the downward API, giving the hub stable per-replica identifiers. OSS deployments leave `support.enabled=false` — the chart emits nothing extra, and the application keeps the support module dormant.

## [0.2.1] - 2026-04-13

### Fixed

- Explicitly disable OTLP export when no endpoint is configured, preventing startup warnings

## [0.2.0] - 2026-04-13

### Added

- **`keycloak.backchannelBaseUrl`**: New value for split-horizon deployments where the server-side Keycloak URL differs from the browser-facing one.

### Changed

- **BREAKING: Split Keycloak config into `oidc` and `keycloakAdmin`**: The single `keycloak` block is now two separate sections — `oidc` for browser login and `keycloakAdmin` for admin/bootstrap wiring — so each can be configured independently.
- **BREAKING: Orthogonal Spring profile restructuring**: Profiles are now single-concern and composable. See app changelog `v0.14.0` for migration table.

## [0.1.0] - 2026-03-03

### Added

- Initial Helm chart for Kubernetes deployment
- Published to OCI registry at `oci://ghcr.io/epistola-app/charts/epistola`
- Separate versioning from the application using `chart-X.Y.Z` tags
- CloudNativePG (CNPG) support for PostgreSQL database management
- Prometheus metrics and Grafana dashboards (5 dashboards deployed as Grafana Operator CRDs)
- Startup probes and observability configuration
- Pod and container security contexts (readOnlyRootFilesystem, seccompProfile, capability drops)
