# ADR 0055: Localizing the user interface

- **Status:** Proposed (2026-11-29)
- **Date:** 2026-11-29
- **Deciders:** Epistola team
- **Tags:** i18n, ui, editor, errors
- **Related:** `TenantLocaleResolver` (the locale a document renders in, which this ADR leaves
  alone), [`docs/feature-toggles.md`](../feature-toggles.md)

## Context

Epistola's screens are English only, and Dutch is needed. The suite already localizes the
**documents** it generates: `TenantLocaleResolver` picks a render locale from the variant, then the
tenant (`tenants.default_locale`), then `epistola.i18n.default-locale`, and number and date
formatting follow it. Nothing localizes the **interface**: there is no `MessageSource`, no message
bundle, no `#{…}` in any template, no lookup in the editor, and no language on a user. Every label
is an English literal where it is used.

A scan of `main` (regex counts, roughly ±30%) puts the text to move at 3,300–4,000 strings:

| Where                                                       | Size                                               | Strings      |
| ----------------------------------------------------------- | -------------------------------------------------- | ------------ |
| Thymeleaf templates, 105 in the app and 30 in eight modules | 135 files, 16k lines                               | ~2,000–2,500 |
| Kotlin text shown on screen (handlers, support, quality)    | ~560 literals, 61 `"error" to "…"` model entries   | ~400         |
| Domain errors that reach a screen                           | 151 `ValidationException` sites, 156 `validate {}` | ~300         |
| Static JS                                                   | 23 files                                           | ~45          |
| The editor (Lit and ProseMirror)                            | 199 files, 45k lines, 511 `` html` `` templates    | ~500–700     |

Only 78 `ValidationCode`s exist and most validation sites use `GENERIC`, so most errors have no
identity a translation could hang from. Enum constants reach the screen through one place,
`#labels.of(…)` (`LabelsDialect`), which turns `IN_PROGRESS` into "In progress".

Tests assert on English text in 754 places across 216 Kotlin test files, and in 253 places in the
editor's tests.

Each module owns its migrations, handlers and templates. Eight modules besides the app ship
templates, among them the support tier, which an installation may leave out.

## Decision

### 1. The web UI is localized, in English and Dutch

In scope: Thymeleaf templates, Kotlin text that ends up on a screen (handler messages, errors shown
in a form or a toast, enum labels), static JS, and the editor.

Out of scope, and English:

- **The REST API and MCP.** Their callers are systems and language models. REST already carries a
  machine-readable `code`; a localized `detail` can be added later through `Accept-Language`
  without breaking anyone.
- **Log messages.** They stay constant English patterns (`LogMessageTemplateTest`).
- **Bundled catalog content** (system and demo templates, code-list labels). That is data, and the
  language of a document is already a variant's concern.
- **Dates on screen** keep their ISO form (`yyyy-MM-dd HH:mm`), which reads the same in both
  languages.

### 2. Text lives in the module that owns it

A module's text is a bundle at a fixed path:

```text
src/main/resources/i18n/<bundle>.properties       English, the default and the fallback
src/main/resources/i18n/<bundle>_nl.properties    Dutch
```

The bundle is named after the module (`quality`, `support`, `support-requests`). Every key starts
with the bundle name (`quality.findings.title`), so a key's owner is visible and two modules cannot
collide. Files are UTF-8.

- **`common`**, in `epistola-web`, holds words every screen uses (Save, Cancel, Delete, Close).
- **`core`**, in `epistola-core`, holds the domain's error messages, since core owns the errors.
- **The app** (`apps/epistola`) holds the text of its own pages, in bundle `app`.
- **The editor** keeps `modules/editor/src/main/i18n/editor.properties` and `editor_nl.properties`.
- **Enum labels** are the one exception to the prefix rule: `label.<EnumSimpleName>.<CONSTANT>`,
  in the bundle of the module that owns the enum, so `#labels.of(…)` can find them without knowing
  the module. Their names must be unique across bundles.

### 3. One message source finds every bundle

`epistola-core` registers the `MessageSource`, next to the existing locale code in
`app.epistola.suite.i18n`. At startup it finds every `classpath*:i18n/*.properties` that has no
locale suffix and uses those as its bundles. Spring's own `spring.messages.basename` takes a fixed
list, and a fixed list would have to know which optional modules an installation includes. With
the scan, a module on the classpath brings its text and a module left out takes it away.

A key missing in Dutch falls back to English. A key missing in English is an error: tests fail on
it, and production shows the key itself rather than an empty string.

### 4. One message format

Messages use `java.text.MessageFormat`: positional arguments (`{0}`), and `choice` for plurals
(`{0,choice,1#1 finding|1<{0} findings}`). Every message goes through the formatter, with or without
arguments (`alwaysUseMessageFormat`), so the apostrophe rule is the same everywhere: a literal `'`
is written `''`. Dutch needs that constantly ("foto''s", "pagina''s").

English and Dutch share one plural rule (one, other), so `choice` is enough. Moving to ICU
MessageFormat is the trigger for the first language whose plurals differ; the bundles would then be
rewritten once.

The editor and static JS format the same subset (positional arguments and `choice`) with a small
formatter of their own, so a message reads the same on either side.

### 5. A person chooses the interface language

The interface language is resolved per request, in this order:

1. **`users.ui_locale`**, a new nullable column (`en` or `nl`), set on the profile page.
2. **The browser's `Accept-Language`**, matched against the supported languages.
3. **English.**

This is Spring's `localeResolver` bean (the name `TenantLocaleResolver` deliberately avoids). It is
separate from `tenants.default_locale` and the render chain: a tenant's documents being Dutch says
nothing about the language of the person editing them. `<html lang>` follows the resolved locale.
The embedded editor takes the host's language from its embed configuration.

### 6. Kotlin hands keys to the screen, not text

- **Handlers** put a message key and its arguments in the model, and the template resolves them.
- **`ValidationException`** gains a message key and arguments beside its `code` and `field`. The
  UI resolves them in the person's language. REST and MCP resolve them in English, and the English
  bundle carries today's wording, so no REST `detail` changes.
- **`#labels.of(…)`** looks up `label.<EnumSimpleName>.<CONSTANT>`, falling back to today's
  generated English, so a screen never shows a constant.

### 7. Browser code gets its text from the same bundles

- **Static JS** reads its strings from a JSON block (`<script type="application/json">`) that the
  page chrome renders with the keys the page needs, in the resolved language. The editor's
  `#editor-config` block already works this way, so no inline script is added under the CSP.
- **The editor** compiles its two `.properties` files into the bundle at build time through a Vite
  plugin, so the dev server and embedded use need no server round trip. It takes the language from
  `#editor-config` and looks text up through one `t(key, ...args)` helper.

### 8. Translators get one file

`pnpm i18n:export` writes every key of every bundle to one CSV (key, bundle, English, Dutch) that a
translator or reviewer can edit in a spreadsheet. `pnpm i18n:import` writes their changes back into
the module files. Developers still add English and Dutch in the same pull request; the export is
for review and for catching up in bulk. A Dutch glossary (`docs/i18n-glossary.md`) fixes the words
for the suite's own terms (template, stencil, catalog, release, variant, tenant) so every screen
uses the same ones.

### 9. A guard keeps it that way

A guard in `modules/guards` checks every bundle:

- English and Dutch have the same keys;
- every key starts with its bundle's name (or is a `label.` key), and no key is defined twice;
- every key is used; a key built at runtime is covered by a prefix the code declares;
- no message holds a single `'`;
- no template holds bare text, ratcheted: an allow-list of today's offenders that may only shrink,
  as `DriftRatchetTest` does for logging.

Tests run in English, so the existing assertions on English text keep working. Each page gets one
Dutch smoke test that fails if an unresolved key is shown.

## Options considered

- **One root folder with every bundle** (`i18n/` at the repository root). One place to look and the
  simplest hand-off to a translator. Rejected: a module's text would live outside the module, the
  support tier's text would ship in installations that leave the support tier out, and each module's
  integration tests (each has its own test application) would need the root folder wired in. The
  export in section 8 gives translators the single place without moving the files.
- **Per module, without an export.** Rejected for translators only: about ten places to work
  through. The export costs a day or two.
- **A translation management system** (Weblate, Tolgee, Crowdin) as the single place. Deferred: too
  much for two languages and one team. It syncs into the files of section 2, so adopting one later
  changes nothing here.
- **`@lit/localize` for the editor.** Rejected: its source is XLIFF with its own extraction step, a
  second pipeline beside the server's.
- **JSON bundles instead of `.properties`.** Rejected: Spring and Thymeleaf read `.properties`
  natively, and one format on both sides is the point. The Vite plugin reads `.properties` too.
- **ICU MessageFormat now.** Deferred: it pays off with plural rules English and Dutch do not have,
  and ICU4J is a large dependency for that.
- **The interface language from the tenant.** Rejected: a tenant's default locale is the language of
  its documents, and people in one tenant may read different languages.
- **Localizing REST and MCP.** Deferred, see section 1. Additive when wanted.

## Consequences

- **Every change that shows text adds it twice**, in English and Dutch, and the guard refuses one
  without the other.
- **`users` gains a nullable column.** It is additive; an older release ignores it, so the
  migration is rollback-compatible.
- **No stable surface changes.** REST and MCP text stays English and unchanged, no configuration
  property is added, and the stored content of catalogs is untouched.
- **Dutch runs 15–30% longer**, and its long compound words overflow buttons, tabs and table
  headers. Layout needs a pass, not only the text.
- **`ValidationException` gets a key at about 300 sites.** This is the messiest part of the work:
  messages are built from values and most have no code. Leaving it for later means Dutch screens
  showing English errors.
- **The Dutch option stays behind a feature toggle** until every screen is covered, so no one sees
  a half-translated interface.

## Delivery

Estimated at 35–55 person-days in total.

| Step | What                                                                                                                                                                                       | Days  |
| ---- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | ----- |
| 1    | Foundation: message source, locale resolver, `users.ui_locale` and the profile switch behind a toggle, `common` bundle, guard with its ratchet, `<html lang>`; one page section end to end | 3–5   |
| 2    | Templates, per module                                                                                                                                                                      | 10–15 |
| 3    | Kotlin text and `ValidationException` keys                                                                                                                                                 | 5–8   |
| 4    | Static JS                                                                                                                                                                                  | 1–2   |
| 5    | The editor: `t()`, the Vite plugin, registry labels, shortcuts, the walkthrough                                                                                                            | 8–12  |
| 6    | Dutch: glossary, translation, review; the export and import commands                                                                                                                       | 4–6   |
| 7    | Layout pass and Dutch smoke tests; the toggle comes off                                                                                                                                    | 4–6   |

Step 1 settles the pattern on one section before the bulk of the work starts. Steps 2 to 5 can run
in parallel once it has landed.
