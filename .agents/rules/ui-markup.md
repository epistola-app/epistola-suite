---
paths:
  - "**/templates/**/*.html"
  - "**/static/**/*.js"
  - "**/static/**/*.css"
---

# Markup and browser behaviour

A strict Content Security Policy is enforced on every UI response (`SecurityConfig.kt`):
`script-src 'self'` — no `'unsafe-inline'`, no `'unsafe-eval'`, no external origins
([ADR 0010](../../docs/adr/0010-strict-script-src-csp.md)). `CspTemplateComplianceTest` fails the
build, and a CSP violation in the browser console fails a UI test.

- **No executable inline `<script>` anywhere.** Behaviour lives in a static JS file —
  `apps/epistola/src/main/resources/static/js/`, or a feature module's own `static/` directory. The
  shell uses `hx-boost="true"`, so navigation is an HTMX body swap and per-page `<head>` scripts
  never reload; app-wide behaviours are registered in `fragments/htmx.html`.
- **No inline `on*=` attributes** (`onclick=`, `onchange=`, …) and no `hx-on::*` / `hx-on-*`, which
  `eval()`. Instead put a `data-*` hook on the element and add a **delegated listener** on
  `document` in static JS — installed once, HTMX events bubble, so it works for markup present at
  load and for anything swapped in later.
- Generic hooks already exist in `static/js/behaviors.js` — `data-open-dialog`, `data-close-dialog`,
  `data-confirm-url`, `data-confirm-submit`, `data-reset-on-success`, `data-copy-source` — reuse
  before inventing. Note `data-open-dialog` is a _click_ trigger; a dialog arriving by HTMX swap is
  opened by `data-dialog-mount` on the container.
- **Server data reaches JS as inert JSON**, never as code: `<script type="application/json"
  id="…" th:inline="javascript">` parsed from static JS, with initialization driven by `htmx:load`
  (it fires for the first page and every swap — guard with a `data-…-mounted` attribute). Small
  values can ride `data-*` attributes.
- `style-src` still allows `'unsafe-inline'`, deliberately, so inline `style=` is fine.

## Whether to offer the control at all

Separate question, separate card: [`ui-affordances.md`](ui-affordances.md) — a control appears only
when the principal may act _and_ there is something to act on. It loads alongside this one.

## The other markup guards

- Use design-system classes; `DesignSystemClassTest` rejects invented ones
  ([`docs/brandguide.md`](../../docs/brandguide.md)).
- A static script imports no literal address, only one the server renders with its version: `data-editor-module-url`, `window.importEditorModule` (`StaticScriptImportTest`).
- Icons come from the sprite via `epistola-web/icon` (`IconUsageTest`), page headers from `epistola-web/page-header` (`PageHeaderUsageTest`).
- Text inputs carry `maxlength` matching the domain limit (`InputMaxLengthTest`).
- UI must never call `/api/**` (`UiRestApiSeparationTest`).
- Page-header actions are filled or outlined, never ghost (`PageHeaderActionStyleTest`).
- Row actions are labelled, outlined buttons (`RowActionLabelTest`); labels are sentence case (`SentenceCaseLabelTest`).
- No `th:if`/`th:unless` beside `th:replace`/`th:insert`: the fragment renders first
  (`ThymeleafPrecedenceTest`).
- A fixed-layout table has one `<col>` per header cell (`TableColumnsTest`); content stays in its
  column, no viewport-sized negative margins (`NoViewportBreakoutTest`).
- `hx-boost="false"` on a `/logout` form (`LogoutNotBoostedTest`) and an editor link (`EditorLinksNotBoostedTest`).
- Resource lists are a catalog's (`/catalogs/{catalog}/themes`); nothing links to a tenant-wide
  one (`NoTenantWideListTest`).

## Verify

```bash
./gradlew :modules:guards:test
```
