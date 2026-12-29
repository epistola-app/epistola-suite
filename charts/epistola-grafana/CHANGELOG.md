# Epistola Grafana Chart Changelog

## [Unreleased]

### Added

- **The chart is signed with cosign.** To check version X.Y.Z:
  `cosign verify ghcr.io/epistola-app/charts/epistola-grafana:X.Y.Z --certificate-oidc-issuer https://token.actions.githubusercontent.com --certificate-identity https://github.com/epistola-app/epistola-suite/.github/workflows/helm.yml@refs/tags/epistola-grafana-X.Y.Z`

## [0.2.0] - 2026-10-13

### Added

- Database statement latency p95 on the Infrastructure dashboard and the
  effective document-generation concurrency on the Generation dashboard, so
  database-pressure worker throttling is visible alongside pool saturation.

## [0.1.1] - 2026-07-05

### Added

- `grafana.allowCrossNamespaceImport` value (default `false`), rendered on the `GrafanaFolder`, all `GrafanaDashboard`s and the `GrafanaAlertRuleGroup`. grafana-operator only binds a CR to a Grafana instance in the **same namespace** unless this is set; enable it when a central Grafana (e.g. in an `observability` namespace) must adopt dashboards defined in an application namespace. Without it the CRs report `NoMatchingInstance` and never reach Grafana.

## [0.1.0] - 2026-07-05

### Added

- Initial release. Grafana dashboards (Overview, Generation, Infrastructure, Mediator, API Security) and alert rules for Epistola Suite, as grafana-operator custom resources, extracted from the `epistola` app chart so the app chart no longer depends on grafana-operator. Dashboards and alerts anchor to a `GrafanaFolder` by a **pinned `folderUID`** (stable by construction), avoiding grafana-operator's immutable-`folderRef` upgrade trap. Configure via the top-level `grafana.*` values (`enabled`, `instanceSelector`, `datasourceUid`, `folder.{title,uid}`). Requires grafana-operator + its CRDs installed in the cluster.
