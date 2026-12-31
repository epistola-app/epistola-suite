# Feature Toggles

## Overview

Epistola supports per-tenant feature toggles, allowing tenant managers to enable or disable optional features for their tenant. This provides fine-grained control over which capabilities are available without code changes or redeployment.

## Architecture

Feature toggles use a **two-tier resolution** model:

1. **Global defaults** — configured in `application.yaml` under `epistola.features.*`; the Helm chart
   sets them through `features.*`
2. **Tenant overrides** — stored in the `feature_toggles` database table

When checking whether a feature is enabled, the system first looks for a tenant-specific override. If none exists, it falls back to the global default. If neither is configured, the feature defaults to disabled.

**No feature is gated on the support connection.** Support requests are freely usable locally and keep a
plain `FeatureDefaults` default of **on**, whether or not the installation is connected to the
Epistola support service. What the support service grants (its OAuth scopes, see
[`support-protocol.md`](support-protocol.md)) decides only what is _sent_ to Epistola, not what is
usable here. The `FeatureEntitlementGate` SPI that `ResolveAvailableFeatures` composes stays, with no
implementation.

```
Request → FeatureToggleService.isEnabled(tenantKey, featureKey)
            ├── DB override exists? → use it
            └── No override → FeatureDefaults.isEnabled(featureKey) → YAML config value
```

## Key Classes

| Class                  | Location                                       | Purpose                                                                              |
| ---------------------- | ---------------------------------------------- | ------------------------------------------------------------------------------------ |
| `KnownFeatures`        | `modules/epistola-core/.../features/`          | Registry of all feature keys + display metadata (title, description, maturity stage) |
| `FeatureDefaults`      | `modules/epistola-core/.../features/`          | Global defaults from `application.yaml`                                              |
| `FeatureToggleService` | `modules/epistola-core/.../features/`          | Resolves effective state (DB override or default)                                    |
| `FeatureKey`           | `modules/epistola-core/.../common/ids/`        | Typed value class with slug validation                                               |
| `SaveFeatureToggle`    | `modules/epistola-core/.../features/commands/` | Upserts a tenant override                                                            |
| `DeleteFeatureToggle`  | `modules/epistola-core/.../features/commands/` | Removes a tenant override (reverts to default)                                       |
| `GetFeatureToggles`    | `modules/epistola-core/.../features/queries/`  | Returns all features with resolved state                                             |

## How to Add a New Feature Toggle

1. **Register the feature** in `KnownFeatures` (key + display metadata). The optional `stage`
   defaults to `STABLE`; set `BETA`/`ALPHA` to render a maturity badge (see
   [Feature maturity](#feature-maturity-alpha--beta)):

   ```kotlin
   val MY_FEATURE = FeatureKey.of("my-feature")
   val all: List<FeatureKey> = listOf(SUPPORT_REQUESTS, MY_FEATURE)
   val metadata: Map<FeatureKey, FeatureMetadata> = mapOf(
       SUPPORT_REQUESTS to FeatureMetadata("Support requests", "Send support requests from the app."),
       MY_FEATURE to FeatureMetadata("My feature", "Description of my feature.", stage = FeatureStage.BETA),
   )
   ```

2. **Add the default** in `FeatureDefaults`:

   ```kotlin
   data class FeatureDefaults(
       val supportRequests: Boolean = true,
       val myFeature: Boolean = false,
   ) {
       fun isEnabled(featureKey: FeatureKey): Boolean = when (featureKey) {
           KnownFeatures.SUPPORT_REQUESTS -> supportRequests
           KnownFeatures.MY_FEATURE -> myFeature
           else -> false
       }
   }
   ```

3. **Set the global default** in `application.yaml`:

   ```yaml
   epistola:
     features:
       support-requests: true
       my-feature: false
   ```

4. **Use the toggle** in your code:
   - **Kotlin**: read the resolved map through the mediator — `ResolveFeatureToggles(tenantKey).query()`
     for UI rendering and background work, `GetFeatureToggles` behind `TENANT_SETTINGS` for the admin
     page. Never inject `FeatureToggleService` (house idiom in `AGENTS.md`).
   - **Thymeleaf templates**: resolve the toggle in the handler, or in a UI contributor through
     `UiRequestContext.tenantKey`, and put a flag on the model.

### Telling API clients

A toggle is about a tenant. What a _version_ of Suite supports is a separate list, which an
authenticated `POST /api/ping` returns as `details.features`, whatever the toggles say. When a feature
adds something to the REST API that the contract names in its `ServerFeature` enum, add it to the list
in `EpistolaSystemApi` in the same change that makes it work.

## Database Schema

```sql
CREATE DOMAIN FEATURE_KEY AS VARCHAR(50)
    CHECK (VALUE ~ '^[a-z][a-z0-9]*(-[a-z0-9]+)*$');

CREATE TABLE feature_toggles (
    tenant_key  TENANT_KEY  NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    feature_key FEATURE_KEY NOT NULL,
    enabled     BOOLEAN     NOT NULL,
    PRIMARY KEY (tenant_key, feature_key)
);
```

The `FEATURE_KEY` domain enforces the same slug pattern as the Kotlin `FeatureKey` value class: lowercase letters, digits, and non-consecutive hyphens, 3-50 characters.

## UI

The feature toggles management page is at `/tenants/{tenantId}/features` (Settings > Features in the navigation). It requires the `TENANT_SETTINGS` permission (manager role).

## Access Control

| Operation             | Permission        |
| --------------------- | ----------------- |
| View feature toggles  | `TENANT_SETTINGS` |
| Save feature toggles  | `TENANT_SETTINGS` |
| Delete feature toggle | `TENANT_SETTINGS` |

## Feature maturity (Alpha / Beta)

A feature can advertise its release maturity via `FeatureMetadata.stage`
(`KnownFeatures.FeatureStage`):

| Stage    | Badge    | Meaning                                 |
| -------- | -------- | --------------------------------------- |
| `STABLE` | _(none)_ | Default — no marker is shown.           |
| `BETA`   | Beta     | Feature-complete but still stabilizing. |
| `ALPHA`  | Alpha    | Experimental / less stable.             |

A non-stable stage renders a small badge **on every surface the feature appears
on**: its nav item (desktop + mobile dropdowns), its own page header, and the
admin Features list. The stage is the single source of truth — set it once in
`KnownFeatures.metadata` and all three surfaces pick it up.

Each non-stable stage carries both its user-facing `label` and the design-system
`badgeClass` (e.g. `BETA → "badge-beta"`). The templates use `stage.badgeClass`
directly (no string-building), and the matching `.badge-*` rule lives in
`modules/design-system/components.css`. `FeatureStageTest` fails the build if a
stage is missing its CSS rule, so a new stage cannot ship as an unstyled badge.

To mark a feature beta, just set `stage = FeatureStage.BETA` on its
`FeatureMetadata` entry — nothing else is required. To **add a new stage**:
add the enum constant (with `label` + `badgeClass`) and a matching `.badge-*`
rule in `components.css`.

## Current Features

| Key                      | Description                                                           | Stage  | Default |
| ------------------------ | --------------------------------------------------------------------- | ------ | ------- |
| `support-requests`       | Support → Support requests (sent on with the connection and consent)  | Stable | `true`  |
| `quality`                | Quality checks ledger, report, and template-editor panel              | Alpha  | `false` |
| `ai-chat`                | AI chat panel in the template editor                                  | Alpha  | `false` |
| `editor-walkthrough`     | Guided in-editor tour of the template editor (client-side onboarding) | Alpha  | `true`  |
| `catalog-publishing`     | Durable publication of catalog releases cut here to Epistola Exchange | Alpha  | `false` |
| `catalog-installing`     | Browsing Epistola Exchange and installing catalogs published there    | Alpha  | `false` |
| `resource-relocation`    | Organise catalogs: rename and move resources, create shared catalogs  | Stable | `true`  |
| `interactive-generation` | A form that completes a generation request's data (contract ADR 0011) | Alpha  | `false` |
| `standard-texts`         | Texts a template offers for its rich-text fields (standard-texts.md)  | Alpha  | `false` |

`catalog-publishing` and `catalog-installing` are additionally bounded by the
hard, default-off `epistola.exchange.enabled` deployment gate. A feature toggle
alone never permits traffic to Exchange. They are separate keys on purpose: the
directions are different conversations, and switching off publishing must not
silently stop upgrade checks for catalogs already installed. See
[Publishing catalogs to Epistola Exchange](catalog-exchange-publication.md) for
the complete setting precedence.
