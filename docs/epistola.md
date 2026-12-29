# Epistola — Project Overview

Epistola is a multi-tenant document generation platform for creating professional PDF documents from templates with dynamic data binding. It serves two audiences: **developers** who integrate via a REST API to generate documents programmatically, and **business users** who design templates visually in a block-based editor without writing code.

## Use Cases

- **Invoices & statements** — Generate branded invoices from order data, with per-customer layout variants and language localisation.
- **Letters & notifications** — Produce personalised correspondence (reminders, confirmations, welcome letters) from CRM or case-management systems.
- **Contracts & agreements** — Assemble contracts with conditional clauses, dynamic party details, and calculated totals.
- **Reports** — Create data-driven reports with tables, loops over datasets, and expression-based summaries.
- **Batch generation** — Submit bulk jobs to generate hundreds of documents from a single template and a data array.

In all cases the workflow is the same: define a template once in the visual editor, bind it to a data contract (JSON Schema), then call the API with real data to produce a PDF.

## Features

### Template Management

Templates are the central concept. Each template defines:

- **Data contract** — A JSON Schema describing the data the template expects, plus named data
  examples for testing. Editor-created schemas use Draft 7; schemas without an explicit dialect
  default to Draft 2020-12. See [Data Contracts](data-contracts.md) for editing and support details.
- **Variants** — Presentation variations of the same template, tagged by language, brand, or audience (e.g. `en`, `nl`, `corporate`).
- **Ready marks and releases** — Each variant has one working model, edited in place. Marking a
  variant (or a whole template, or the catalog) ready records that its current content is reviewed;
  releasing the catalog captures every resource as it is, and a release is what documents are
  generated from. See [Catalog versioning](catalog-versioning.md#ready-marks).

### Visual Template Editor

A block-based WYSIWYG editor built with Lit 3 web components and ProseMirror for rich text.

**Block types:**

| Type        | Category | Purpose                                                           |
| ----------- | -------- | ----------------------------------------------------------------- |
| Text        | Content  | Rich text with inline expression chips (e.g. `{{customer.name}}`) |
| Container   | Layout   | Generic wrapper for grouping blocks                               |
| Columns     | Layout   | Multi-column layout with configurable widths                      |
| Table       | Layout   | Structured table with header rows and dynamic column widths       |
| Conditional | Logic    | Show/hide content based on a data expression                      |
| Loop        | Logic    | Repeat content for each item in an array                          |
| Page break  | Page     | Force a page break in PDF output                                  |
| Page header | Page     | Repeated header on every page                                     |
| Page footer | Page     | Repeated footer on every page                                     |

**Editor capabilities:**

- Drag-and-drop block reordering (Atlassian Pragmatic DnD)
- Undo/redo with separate stacks for block operations and rich-text editing
- Autosave with debounce (3 s) and manual save (Ctrl+S)
- Live PDF preview panel with resizable split view
- Data contract manager with schema editing, example management, and migration assistant
- Expression dialog with live evaluation preview and JSONata quick reference
- Resolved expression values displayed inline in chips

### Dynamic Expressions

Templates support two expression languages, stored per expression:

| Language              | Implementation               | Use case                                                               |
| --------------------- | ---------------------------- | ---------------------------------------------------------------------- |
| **JSONata** (default) | Dashjoin JSONata (Java)      | Concise data transformation — paths, filters, aggregations, formatting |
| **Simple path**       | Custom lightweight evaluator | Fast, safe dot-path traversal only                                     |

JavaScript expressions are no longer supported: they are rejected on save and fail to render
(see [`generation.md`](generation.md#javascript-expressions-removed)).

Expressions are used for data binding in text blocks, conditional visibility, loop iteration, and calculated values.

### PDF Generation

Server-side rendering via **iText Core 9.5.0** — direct PDF construction from the node/slot graph, with no intermediate HTML step.

| Document complexity                       | Typical render time |
| ----------------------------------------- | ------------------- |
| Simple (text + table)                     | 10–50 ms            |
| Complex (loops, conditionals, multi-page) | 50–200 ms           |

The rendering pipeline: load the template variant from a catalog release → evaluate expressions against input data → traverse node/slot graph → map each node type to an iText element (Paragraph, Table, Div, AreaBreak, etc.) → apply resolved styles → write PDF bytes.

Page headers and footers are rendered via iText event handlers so they repeat on every page automatically.

### Theming

Themes are reusable style definitions that can be shared across templates. A theme provides:

- **Document styles** — Default typography, colours, and alignment.
- **Page settings** — Paper format (A4, Letter), orientation, margins.
- **Block style presets** — Named style sets (like CSS classes) applicable to specific block types.

**A theme that inherits from others** (contract ADR 0015). A theme can list other themes of its catalog, or
of a catalog it depends on, that it inherits from (`inheritsFrom`), and then stores only what differs:

- A later theme in the list wins over an earlier one, and the theme itself over all of them. A theme
  that several of them inherit from counts once, below them.
- Styles are inherited per style, and presets per preset and per style. A shorthand such as `margin`
  replaces every inherited side. A theme with page settings decides the paper format and orientation;
  the margins and background color it leaves out are inherited. An inherited value cannot be unset,
  only replaced: in the theme editor, a border by "None" and a yes/no setting by "No".
- An inherited font is the one of the catalog of the theme that sets it.
- A release renders with the bases of the releases it was published with; a later release of a base
  changes nothing until the catalog takes it. Each base is read from the release that the theme naming
  it pins, in a draft as in a release, also when two catalogs pin different releases of a third.
- A theme and everything it inherits from are at most ten themes, and a theme never inherits from itself.
  A theme another one inherits from cannot be deleted. A theme's usage lists what uses it through
  another theme, and the themes that inherit from it.
- The theme editor shows what each empty field inherits and from which theme. Over REST,
  `.../themes/{themeKey}/resolved` gives the theme with what it inherits and where each value came
  from; `get_theme` with `resolved` does so over MCP, without the origins.

**Style cascade** (lowest → highest priority):

1. Theme document styles, with what the theme inherits from other themes
2. Template document style overrides
3. Block style preset (its styles come from the theme)
4. Block inline styles

**Theme selection cascade** (highest → lowest priority; contract ADR 0007):

1. Variant-level theme override (`themeRef` in the template document)
2. Template-level default theme
3. The catalog's default theme, which each catalog version carries (a published version renders with
   the one it was published with)
4. None: the rendering defaults alone

The tenant's **house theme** is a starting value only: a new catalog starts with it as its default
theme, and "apply house theme to all catalogs" sets it on every catalog that can be changed here. No render reads it.
Applying it drops a catalog's declaration of the catalog the replaced theme came from when nothing
else in it uses that catalog. The catalog the house theme lives in cannot be deleted while it is the
house theme.

**Presets.** A catalog declares the block style presets its content may use (key, name, description);
each theme gives them their styles. Its available presets are its own plus those of the catalogs it
depends on; the editor offers exactly those, a block naming another one is refused once the catalog
itself declares any, and the quality ledger reports a block whose preset its theme does not style. Both
settings are on the catalog's Themes page, over REST on a catalog version, and over MCP
(`get_catalog_theme_settings`, `set_catalog_theme_settings`, `apply_house_theme`).

The theme editor lists the available presets, each styled by this theme, inherited or not styled yet,
and then the presets only this theme or one it inherits from has. A new preset is added to the catalog's list
(`DeclareCatalogPreset`), as can be one only a theme has. The first preset a catalog declares
brings along those its themes style and its blocks name, but for those a catalog it depends on
declares, because from then on a block naming another one is refused. The theme editor and the catalog's list show which templates and stencils use a preset
(`GetPresetUsage`), in this catalog and in those that depend on it.

### Multi-Tenancy

All data is isolated per tenant. Every entity (templates, themes, environments) belongs to a tenant via foreign keys with cascading deletes. Tenants are identified by a slug (e.g. `acme-corp`). Users are linked to tenants through memberships with roles.

Supports both SaaS multi-tenant deployment and self-hosted single-tenant deployment.

### Environment Management

Environments represent deployment stages (e.g. `staging`, `production`). An environment serves any
number of releases of each catalog; deploying adds one beside the others, undeploying removes one.
Undeploying is never refused because another served release renders with that release: it keeps
using it implicitly, and a release used only implicitly has no deployment to remove.
This enables:

- Testing a new release in staging before promoting it to production.
- Rolling back by undeploying the newer release, which moves generation back to the next one served.
- Serving an older release beside a newer one, for callers that select it.
- Running different releases in different environments simultaneously.

Generation that names an environment renders the highest release of the template's catalog it
serves, or the highest that satisfies the request's `version` selector (npm range grammar, an exact
version included), bound when the request is accepted. Without an environment the candidates are
every release that kept its content. No candidate satisfying the selector refuses the request.

A release renders with the releases of other catalogs it was cut with (its pinned dependencies,
direct and transitive), from the tenant's copy whatever the environment serves. Deploying it makes
the environment use them implicitly: they are not deployed, and the environment's page lists them
under "Comes along". Deploying them as well is a choice: deploy that catalog, or ask for them
(`includeDependencies`), which deploys the ones not served yet in the same transaction. Only a
pinned release nothing could render from refuses the deployment (`release-dependencies-missing`,
409): one the tenant does not have (`UNAVAILABLE`; it is not fetched from its registry). A pin that recorded no release (a release imported from
catalog wire v7) cannot be checked and is skipped.

Each environment has a page listing every release it serves and its history: every deploy and
undeploy, naming the release and who made the change, recorded in the same transaction as the change.

### REST API

- Under `/api/`, separate from internal UI endpoints. The version is in the media type
  (`application/vnd.epistola.v2+json`), not the path.
- OpenAPI 3.1 specification, owned by the external `epistola-contract` repository.
- RFC 9457 problem detail error responses.
- Supports single and batch document generation with job tracking.

### Document Generation Jobs

Batch generation is tracked as jobs with status progression: `PENDING` → `PROCESSING` → `COMPLETED` / `FAILED`. Includes adaptive batch sizing, stale job recovery, and partition-based cleanup.

## Technology Stack

### Backend

| Component   | Technology                          |
| ----------- | ----------------------------------- |
| Framework   | Spring Boot 4.1                     |
| Language    | Kotlin 2.4 on JDK 25                |
| Database    | PostgreSQL                          |
| SQL mapping | JDBI 3                              |
| Migrations  | Flyway                              |
| JSON        | Jackson 3                           |
| PDF engine  | iText Core 9.5.0 (direct rendering) |
| JSONata     | Dashjoin JSONata (Java)             |
| JSON Schema | Draft 2020-12 validation            |

### Frontend

| Component            | Technology                           |
| -------------------- | ------------------------------------ |
| Server rendering     | Thymeleaf                            |
| Dynamic interactions | HTMX                                 |
| Editor               | Lit 3 (web components) + ProseMirror |
| Drag & drop          | Atlassian Pragmatic DnD              |
| Editor build         | Vite 8, TypeScript 7                 |
| Editor tests         | Vitest                               |

The frontend uses **server-side rendering** with Thymeleaf and HTMX for most pages (navigation, forms, lists). Only components that require rich client-side interactivity — primarily the template editor — are built as embedded JavaScript modules. This avoids the complexity of a full SPA while keeping the interactive editor experience.

### Infrastructure

| Component     | Technology                                      |
| ------------- | ----------------------------------------------- |
| Build system  | Gradle (Kotlin DSL) + pnpm workspace            |
| Containers    | Docker (Spring Boot Buildpacks)                 |
| Orchestration | Helm / Kubernetes                               |
| CI/CD         | GitHub Actions                                  |
| Tool versions | mise                                            |
| API docs      | Redocly (OpenAPI 3.1)                           |
| Linting       | ktlint (Kotlin), ESLint + Prettier (TypeScript) |

## Architecture Overview

### Module Structure

```
apps/
  epistola/              → Spring Boot application (UI layer: Thymeleaf + HTMX)

modules/
  epistola-core/         → Business logic (domains, CQRS commands/queries, JDBI, REST API)
  generation/            → Pure PDF rendering (iText, expression evaluation, style application)
  template-model/        → Canonical domain types + JSON Schemas (shared by backend and editor)
  editor/                → Visual template editor (Lit + ProseMirror web components)
  rest-api/              → OpenAPI specification + generated server interfaces
```

### CQRS / Mediator Pattern

Business logic is organised around **commands** (mutations) and **queries** (reads), dispatched through a central `Mediator` interface. Each domain (templates, themes, environments, documents) defines its own command/query handlers. This decouples the UI/API layer from business logic and makes operations independently testable.

Examples: `CreateDocumentTemplate`, `MarkVariantReady`, `ReleaseCatalogDraft`, `DeployRelease`, `GenerateDocument`, `ListDeployments`.

### UI Handlers vs REST API

The backend has two distinct endpoint layers:

- **UI handlers** — Internal routes for Thymeleaf pages and HTMX fragments. Free to change.
- **REST API** — External endpoints under `/api/`, implementing the [`epistola-contract`](https://github.com/epistola-app/epistola-contract) OpenAPI spec. The version is in the media type, not the path: `application/vnd.epistola.v2+json` for contract 2.x, so a client of another major is answered 406 or 415 rather than misread. It follows the contract's major version under SemVer.

UI code never calls REST API endpoints. This separation is enforced by an automated test.

### Template Document Model

Templates use a **normalised node/slot graph** rather than a deeply nested tree. The `TemplateDocument` contains flat maps of nodes and slots keyed by ID:

```
TemplateDocument
  ├── nodes: { "abc": Node, "def": Node, ... }
  └── slots: { "s1": Slot, "s2": Slot, ... }
```

Each `Node` references its child `Slot` IDs; each `Slot` references its parent `Node` and ordered child `Node` IDs. This flat structure simplifies operations like move, insert, and undo/redo compared to a nested tree.

## Quick Links

| Document                                 | Description                             |
| ---------------------------------------- | --------------------------------------- |
| [README.md](../README.md)                | Setup, build commands, getting started  |
| [CONTRIBUTING.md](../CONTRIBUTING.md)    | Contribution guidelines                 |
| [CHANGELOG.md](../CHANGELOG.md)          | Release history                         |
| [Roadmap](roadmap.md)                    | Development phases and planned features |
| [Generation Architecture](generation.md) | PDF rendering pipeline details          |
| [Data Contracts](data-contracts.md)      | Schema editing, examples, and support   |
| [Editor Features](editor-features.md)    | Editor feature overview                 |
| [Visual Styleguide](brandguide.md)       | UI design system and colour palette     |
| [Testing](testing.md)                    | Test strategy and conventions           |
| [GitHub Workflows](github.md)            | CI/CD pipeline documentation            |
