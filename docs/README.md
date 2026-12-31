# Epistola Suite documentation

This is the **technical** documentation — how the suite is built, deployed and
extended. Everything under `docs/` is indexed here in one place; start with
[Project overview](epistola.md) if you are new, otherwise jump to the topic you
need below.

Looking for **user** documentation — guides and tutorials for authoring
templates and running documents? That is published at
<https://epistola.app/en/learn>.

Repository-level documents live at the root: [`CONTRIBUTING.md`](../CONTRIBUTING.md),
[`CHANGELOG.md`](../CHANGELOG.md), [`SECURITY.md`](../SECURITY.md),
[`SUPPORT_POLICY.md`](../SUPPORT_POLICY.md), [`VULNERABILITIES.md`](../VULNERABILITIES.md),
[`DISCLAIMER.md`](../DISCLAIMER.md), [`CODE_OF_CONDUCT.md`](../CODE_OF_CONDUCT.md) and
[`AGENTS.md`](../AGENTS.md) (conventions for AI-assisted contributions; `CLAUDE.md` imports it).

## How to read the Status column

Not every page describes shipped behavior. Each entry is labelled:

| Label                | Meaning                                                                                                                     |
| -------------------- | --------------------------------------------------------------------------------------------------------------------------- |
| **Current**          | Describes behavior as it ships today. Safe to rely on.                                                                      |
| **Alpha** / **Beta** | Ships, but experimental. Breaking changes may land in a MINOR release (see [`AGENTS.md`](../AGENTS.md#stability-contract)). |
| **Proposed**         | A design or plan. Some of it may be built; file paths in it are proposals, not a map of the code.                           |
| **Record**           | A point-in-time artefact — a review, a measurement, sample output. True when written, not maintained.                       |

A page that is not **Current** says so in a `> **Status:** …` blockquote directly
under its title. That banner, not this table, is authoritative.

## Start here

| Doc                                           | Status   | What it covers                                                        |
| --------------------------------------------- | -------- | --------------------------------------------------------------------- |
| [Project overview](epistola.md)               | Current  | What Epistola is, its two audiences, and the core domain model.       |
| [Roadmap](roadmap.md)                         | Proposed | Vision, target audiences, and the phased feature outlook.             |
| [Architecture review](architecture-review.md) | Record   | Module boundaries, integration seams and their security implications. |

## Authoring: templates and the document model

| Doc                                                             | Status  | What it covers                                                                                              |
| --------------------------------------------------------------- | ------- | ----------------------------------------------------------------------------------------------------------- |
| [Editor features](editor-features.md)                           | Current | Components, styling and rendering features available in the template editor.                                |
| [Component registry](component-registry.md)                     | Current | How the TypeScript component vocabulary reaches the backend as a JSON snapshot.                             |
| [Stencils](stencils.md)                                         | Current | Reusable components templates use by reference: one working copy, checked when marked ready and on release. |
| [Stencil placeholders](stencil-placeholders.md)                 | Current | The `placeholder` node: default and fill slots, lexical fill scope, passing parameters, nesting.            |
| [Stencil parameters](stencil-parameters.md)                     | Current | Parameter schemas, binding validation, and render-time parameter scope.                                     |
| [Variant attributes](attributes.md)                             | Current | The tenant attribute registry and attribute-driven variant selection.                                       |
| [Code lists](code-lists.md)                                     | Current | Named `{code, label}` collections that constrain attribute values.                                          |
| [Data contracts](data-contracts.md)                             | Current | The JSON Schema a template accepts, plus example data.                                                      |
| [Data contract storage and compatibility](schema-versioning.md) | Current | How a template's data contract is stored, and the schema compatibility checks.                              |
| [Fonts](fonts.md)                                               | Current | Fonts as catalog resources: modelling, resolution and deterministic rendering.                              |
| [Document locale](locale.md)                                    | Current | The language a document renders in: one BCP-47 locale per render, and the formatting tokens that follow.    |
| [Interface language](ui-i18n.md)                                | Current | The language of the screens (English, Dutch): how it is chosen, where the text lives, and the guard.        |
| [Interface glossary](i18n-glossary.md)                          | Current | Which terms stay English in the Dutch interface (six), the Dutch for every other concept, and the style.    |

## Generating documents

| Doc                                                   | Status   | What it covers                                                             |
| ----------------------------------------------------- | -------- | -------------------------------------------------------------------------- |
| [Document generation](generation.md)                  | Current  | The generation pipeline from request to rendered output.                   |
| [PDF/A compliance](pdfa.md)                           | Current  | PDF/A-2b archival output and the per-template setting that controls it.    |
| [pdfrender worker](pdfrender.md)                      | Beta     | The slim, UI-less render worker that drains the shared job queue.          |
| [Rendering upgrades](rendering-upgrades.md)           | Current  | Upgrading render dependencies without changing existing documents.         |
| [Multi-format output and channels](output-formats.md) | Proposed | Exploratory survey of a second output format (HTML) and delivery channels. |

## Catalogs and resource exchange

| Doc                                                                   | Status   | What it covers                                                                                                 |
| --------------------------------------------------------------------- | -------- | -------------------------------------------------------------------------------------------------------------- |
| [Catalogs & resource exchange](exchange/README.md)                    | Current  | Architecture, data model and import/export flows. Root of the exchange docs.                                   |
| [Wire format v5](exchange/v5/README.md)                               | Record   | Wire version 5, one page per part. 2.0 writes v8, defined by the contract's schemas.                           |
| [Wire format v4](exchange/v4/README.md)                               | Record   | Wire version 4, the oldest version still migrated on import.                                                   |
| [Catalog versioning](catalog-versioning.md)                           | Current  | How a catalog declares a version, how "is this new?" is decided, and ready marks.                              |
| [Catalog contract compatibility](catalog-contract-compatibility.md)   | Current  | Suite impact of adopting the portable `epistola-catalog` aggregate.                                            |
| [Resource reference graph](resource-reference-graph.md)               | Current  | Which resources use which: the data behind organising catalogs and merges (no page of its own).                |
| [Resource relocation](catalog-resource-relocation.md)                 | Current  | Organising catalogs: renaming and moving resources, with everything that uses them updated (ADR 0042).         |
| [Resource identity migration](catalog-resource-identity-migration.md) | Record   | Separating identity from address, per ADR 0014; superseded where unfinished.                                   |
| [Immutable publication plan](catalog-immutable-publication.md)        | Record   | Where relocation and publication go next: self-contained published artifacts.                                  |
| [Release model v2 plan](catalog-release-model-v2.md)                  | Record   | The major that removes template and stencil versions: work packages, data migration, upgrade path.             |
| [Catalog workspace navigation](catalog-workspace-navigation.md)       | Record   | Working in a catalog version like a branch: context bar, releases read-only, search across catalogs.           |
| [Working on catalogs: the model](catalog-working-model.md)            | Record   | Work freely, control what goes out: next version, published, live, side work; hotfix, stash, shared catalogs.  |
| [The workspace shell](workspace-shell.md)                             | Proposed | The context bar and side nav: inside a catalog (its version, Publish, its pages) and outside one (the tenant). |
| [Version axes](version-axes.md)                                       | Current  | The independent "version" concepts and which question each answers.                                            |
| [Exchange publication](catalog-exchange-publication.md)               | Alpha    | Publishing catalog releases cut here to Epistola Exchange.                                                     |
| [Exchange installation](catalog-exchange-installation.md)             | Alpha    | Browsing Epistola Exchange, installing from it, and how updates are noticed.                                   |
| [Catalog registries](catalog-registry.md)                             | Alpha    | Moving released catalog versions between installations through a container registry.                           |

## Platform runtime

| Doc                                                        | Status  | What it covers                                                             |
| ---------------------------------------------------------- | ------- | -------------------------------------------------------------------------- |
| [Clock](clock.md)                                          | Current | Application time is owned by mediator context, never by `now()`.           |
| [Timers](timers.md)                                        | Current | PostgreSQL-backed cluster timers for delayed and recurring work.           |
| [Cluster resilience](cluster-resilience.md)                | Current | Surviving a degraded or wedged node: liveness, watchdog, recovery.         |
| [Database migrations](migrations.md)                       | Current | Module-owned Flyway migrations on one global namespace.                    |
| [Blob storage](storage.md)                                 | Current | The two binary stores, their lifecycles, and retention.                    |
| [Credential encryption](encryption.md)                     | Current | Encrypting stored secrets so a database dump alone exposes nothing usable. |
| [Feature toggles](feature-toggles.md)                      | Current | Per-tenant toggles and their two-tier resolution.                          |
| [CQRS eventing](eventing.md)                               | Record  | Design record for command eventing; its core ships today.                  |
| [Minimal eventing](minimal-eventing.md)                    | Record  | The original argument for PostgreSQL as the event substrate.               |
| [Horizontal scaling phase 1](horizontal-scaling-phase1.md) | Record  | The cluster-runtime design whose phase 1 has since shipped.                |

## Security and access

| Doc                                   | Status  | What it covers                                                            |
| ------------------------------------- | ------- | ------------------------------------------------------------------------- |
| [Authentication](auth.md)             | Current | Bean-driven auth, profiles, OIDC setup, auto-provisioning, safety guards. |
| [Authorization](authorization.md)     | Current | Roles, permissions, enforcement, and API-key scoping.                     |
| [Keycloak setup](keycloak-setup.md)   | Current | Configuring Keycloak as the OIDC provider.                                |
| [authentik setup](authentik-setup.md) | Current | Configuring authentik as the OIDC provider.                               |

## Integration surfaces

| Doc                                               | Status   | What it covers                                                                              |
| ------------------------------------------------- | -------- | ------------------------------------------------------------------------------------------- |
| [MCP server](mcp.md)                              | Current  | Model Context Protocol tools at `/api/mcp` for AI assistants: read, preview, author drafts. |
| [Iframe embedding](embedding.md)                  | Current  | Embedding the UI in a host page and driving it over `postMessage`.                          |
| [Consumer management API](consumer-management.md) | Proposed | Design for the consumer-management surface defined in `epistola-contract`.                  |

The REST API contract itself is owned by the external `epistola-contract`
package (the suite consumes its generated server interfaces); the controllers
that implement it live in [`modules/rest-api`](../modules/rest-api).

## Operating an installation

| Doc                                                                         | Status   | What it covers                                                                                                       |
| --------------------------------------------------------------------------- | -------- | -------------------------------------------------------------------------------------------------------------------- |
| [Deployment](deployment.md)                                                 | Current  | Deploying with the `charts/epistola` Helm chart.                                                                     |
| [Upgrades](upgrades.md)                                                     | Current  | Additive vs breaking upgrades, rollback, and upgrading 1.x to 2.0.                                                   |
| [Load test results](load-test-results.md)                                   | Current  | Running log of measured throughput, by named hardware profile.                                                       |
| [Metrics & observability](metrics.md)                                       | Current  | Exposed metrics and wiring your own OpenTelemetry pipeline.                                                          |
| [Application logs](application-logs.md)                                     | Current  | Persisting Logback events into a bounded, queryable table.                                                           |
| [Generation statistics](generation-statistics.md)                           | Current  | Documents and previews per tenant, kept after documents are deleted.                                                 |
| [Audit log](audit-log.md)                                                   | Current  | The PII-free, append-only record of who did and read what.                                                           |
| [Version check](version-check.md)                                           | Current  | The default-on daily release and support check, and how to disable it.                                               |
| [Data shared with Epistola](outbound-traffic.md)                            | Current  | What an installation shares, every outbound call, the support badge.                                                 |
| [Epistola support](support.md)                                              | Alpha    | Connecting to Epistola support: applying, services, privacy, telemetry.                                              |
| [Support service protocol](support-protocol.md)                             | Alpha    | How an installation registers with Epistola support, tokens, services.                                               |
| [Support connections for partners](support-partners.md)                     | Alpha    | The protocol a partner implements: requests, usage, escalation.                                                      |
| [Catalog mirror](catalog-mirror.md)                                         | Alpha    | Released catalogs a tenant shares with Epistola for release checks.                                                  |
| [SBOM](sbom.md)                                                             | Current  | CycloneDX SBOM generation for backend and frontend, and scanning it.                                                 |
| [Load testing](loadtesting.md)                                              | Current  | The embedded load-test feature for measuring installation capacity.                                                  |
| [Collect](collect.md)                                                       | Current  | How the collect feed delivers every result once, and the lock it uses.                                               |
| [Collect performance](collect-performance.md)                               | Record   | Measured limits of the v0.3 collect mechanism.                                                                       |
| [Interactive generation](interactive-generation.md)                         | Alpha    | A person completes a document's data in a form before it renders: the flow, the form, the UI, settings.              |
| [Standard texts](standard-texts.md)                                         | Alpha    | Rich text a template offers for a field; its values are filled in from the letter's data when the letter is sent in. |
| [Interactive generation load impact](interactive-generation-load-impact.md) | Record   | What forms cost the pipeline, with and without them; what to fix.                                                    |
| [Adaptive batch polling logs](adaptive-batch-logging.md)                    | Record   | Sample log output showing the shape of adaptive-poll logging.                                                        |
| [v0.4 coordinated rebalance](v04-coordinated-rebalance.md)                  | Proposed | Closing the collect affinity gap with a coordinated ring handover.                                                   |
| [v0.5 push-based collect](v05-push-collect.md)                              | Proposed | Push-based collect with a self-coordinating cluster, no external broker.                                             |

## Feature modules

| Doc                                     | Status   | What it covers                                                       |
| --------------------------------------- | -------- | -------------------------------------------------------------------- |
| [Support requests](support-requests.md) | Current  | In-app support requests, sent on with tenant consent.                |
| [Quality checks](quality.md)            | Alpha    | The findings ledger: sources submit, the ledger owns and reconciles. |
| [Plugin architecture](plugins.md)       | Proposed | How optional feature modules extend the editor and platform.         |
| [AI plugin](ai.md)                      | Proposed | Conversational template editing built on the plugin architecture.    |

## Working on the suite

| Doc                                                                      | Status   | What it covers                                                     |
| ------------------------------------------------------------------------ | -------- | ------------------------------------------------------------------ |
| [Testing guide](testing.md)                                              | Current  | Test profiles, the shared testing module, and the UI-test rules.   |
| [HTMX utilities](htmx.md)                                                | Current  | The Kotlin DSL that binds HTMX to Spring WebMvc.fn endpoints.      |
| [Dialog forms](dialog-forms.md)                                          | Current  | Server-sent, URL-addressable dialogs and their lifecycle helpers.  |
| [`data-testid` reference](data-testid-reference.md)                      | Current  | The soft contract of test ids consumed by the external test suite. |
| [Visual styleguide](brandguide.md)                                       | Current  | Colors, typography, spacing, components and UI patterns.           |
| [Entity ID refactor guide](id-refactor.md)                               | Current  | How to move an entity ID between UUID and slug form.               |
| [Shortcuts: command foundation](shortcuts-command-foundation.md)         | Current  | Command IDs, keybindings and context scoping.                      |
| [Shortcuts: command runtime](shortcuts-command-runtime.md)               | Current  | Key normalization, resolution, chords and event policy.            |
| [Shortcuts: plugin extension guide](shortcuts-plugin-extension-guide.md) | Current  | Adding plugin-provided keyboard shortcuts safely.                  |
| [GitHub repository guide](github.md)                                     | Current  | CI/CD, issue management, releases and community features.          |
| [Agent effectiveness review](agent-effectiveness-review.md)              | Record   | Instruction, skill, changelog and consistency health for AI work.  |
| [Testability improvements](testability-improvements.md)                  | Proposed | A plan for shifting the integration-first test suite.              |

## Decision records

Architecture Decision Records live in [`adr/`](adr/README.md) — that index lists
every record with its status.

## Historical plans

Implementation plans that have been carried out (or abandoned) are kept in
[`plans/`](plans/README.md) for the reasoning they contain. They are **not**
current documentation.

## Conventions for new docs

- **One `# H1`** per file, matching the file's subject.
- **kebab-case filenames**: `resource-reference-graph.md`, not `resource_reference_graph.md`.
- **Status banner.** If the page is not current shipped behavior, put a
  `> **Status:** …` blockquote immediately under the H1 saying what it is —
  design, alpha/beta, or a dated record.
- **Add it here.** A doc that is not in this index is a doc nobody finds.
- **Link with relative paths** so links resolve on GitHub and in an editor.
- Run `pnpm format` before committing; Markdown is formatted too.
