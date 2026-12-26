# CI workflows

`build.yml` is the PR gate. Its shape follows one rule: the test jobs wait for nothing they do not
need. Tool versions come from `.mise.toml` via `mise-action`.

| Job                     | Waits for           | Runs                                                                                                                                                                                                                                                                                                                                         |
| ----------------------- | ------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `compile`               | nothing             | `pnpm build`, then one Gradle call: `checkMigrationVersions checkChangelogFragments checkBundledCatalogVersions ktlintCheck checkContractVersionAlignment testClasses resolveRuntimeDependencies` (the last downloads the runtime-only modules, so the saved dependency cache covers the test jobs); ships the build cache to the other jobs |
| `frontend-checks`       | nothing             | `pnpm lint:check`, `lint:css`, `format:check`, `license:check`, `pnpm test`                                                                                                                                                                                                                                                                  |
| `sbom`                  | `compile`           | CycloneDX SBOMs, third-party notices, VEX export, Trivy (critical fails)                                                                                                                                                                                                                                                                     |
| `test-unit-integration` | `compile`           | `gradle test` split over three runners (`apps`: `:apps:epistola:test`, `core`: `:modules:epistola-core:test`, `other`: every other module); `-Pcoverage` on `main` pushes, the only run that instruments for coverage                                                                                                                        |
| `test-ui`               | `compile`           | `gradle uiTest` (Playwright)                                                                                                                                                                                                                                                                                                                 |
| `coverage`              | both test jobs      | merges the shards' Kover binary reports (`:koverXmlReport -x test`) and commits the coverage badge, `main` pushes only                                                                                                                                                                                                                       |
| `docker`                | tests, checks, sbom | image build per architecture (amd64 on `ubuntu-latest`, arm64 on `ubuntu-24.04-arm`), pushed as `…-amd64`/`…-arm64`; `v*` tags or a PR labelled `publish`                                                                                                                                                                                    |
| `docker-manifest`       | `docker`            | joins both architectures into the multi-arch tags people pull, then signs (`--recursive`) and attests the index                                                                                                                                                                                                                              |

Other gates: `gitleaks.yml` (secret scan), `codeql.yml`, plus `vulnerability-advisories.yml`,
`helm.yml` and `epistola-chart-smoke.yml` on their path filters. Not a gate: `model-test.yml` runs
`modelTest` nightly (1,000 sequences, on `main`), and on a pull request
changing it.

## Rules

- **One Gradle invocation per job.** The configuration cache is never reused across CI jobs, so each
  extra `gradle` call pays a full configuration phase. Add a task to an existing line rather than a
  new step.
- **A check that is not in a workflow is not enforced**, whatever the docs say. `ktlintCheck` and
  `checkContractVersionAlignment` hung off Gradle's `check` for months without running, because CI
  stopped calling `check`. If you document something as enforced, wire it here in the same change.
- Required checks are `compile`, `frontend-checks`, `sbom` and both test jobs
  ([`docs/github.md`](../docs/github.md)).
- Workflow files are owned via `CODEOWNERS`; understand a workflow's blast radius before changing
  it, and say in the PR what you verified.
- Pin third-party actions by commit SHA, as the existing steps do.
- **A step that runs Gradle gets `GITHUB_TOKEN`, its job `packages: read`** (unenforced): a pre-release of
  `epistola-contract` is on GitHub Packages only. On the step, not the job, so that `pnpm install` scripts
  do not see it.
