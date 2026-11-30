# ADR 0057: Localizing the user interface

- **Status:** Accepted (2026-11-30; every screen built, the editor follows)
- **Date:** 2026-11-29
- **Deciders:** Epistola team
- **Tags:** i18n, ui, editor, errors
- **Related:** [`docs/locale.md`](../locale.md) and `TenantLocaleResolver` (the locale a document
  renders in, which this ADR leaves alone)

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

Errors already carry a stable identity: 78 `ValidationCode`s, used at about 230 places, with about
80 validation sites still on `GENERIC` (`VALIDATION_ERROR` on the wire); the known errors outside
validation (access denied, a catalog release missing or released) have problem types with a slug.
Enum constants reach the screen through one place,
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
  without breaking anyone. MCP is fed English wherever its text comes from, including the editor's
  component registry (section 7).
- **Log messages.** They stay constant English patterns (`LogMessageTemplateTest`).
- **Catalog resources**, bundled or authored (templates, themes, code lists and their labels).
  They are values, never translated; the language of a document is already a variant's concern.
- **The in-app changelog**, for now.
- **Dates on screen** keep their ISO form (`yyyy-MM-dd HH:mm`), which reads the same in both
  languages.

The **help page** is prose, not labels, so it is not cut into keys: it has an English and a Dutch
copy (`help.html`, `help_nl.html`), and the handler serves the one for the resolved locale, English
when there is no copy.

### 2. Text lives in the module that owns it

A module's text is a bundle at a fixed path:

```text
src/main/resources/i18n/<bundle>.properties       English, the default and the fallback
src/main/resources/i18n/<bundle>_nl.properties    Dutch
```

The bundle is named after the module (`quality`, `support`, `support-requests`). Every key starts
with `ep.` and the bundle name (`ep.quality.findings.title`), so a key's owner is visible, two
modules cannot collide, and no key clashes with the codes Spring itself looks up in the same message
source (`typeMismatch` and the like, for form binding). Files are UTF-8.

**Keys are internal.** A key may be renamed or removed in any release, and an installation cannot
override a message; offering overrides would make every key a stable surface.

- **`common`**, in `epistola-web`, holds words every screen uses (Save, Cancel, Delete, Close).
- **`core`**, in `epistola-core`, holds the translations of the domain's errors (section 6), since
  core owns the errors.
- **The app** (`apps/epistola`) holds the text of its own pages, in bundle `app`.
- **The editor** keeps `modules/editor/src/main/i18n/editor.properties` and `editor_nl.properties`.
- **Enum labels** are the one exception to the bundle part of the prefix: `ep.label.<EnumSimpleName>.<CONSTANT>`,
  in the bundle of the module that owns the enum, so `#labels.of(…)` can find them without knowing
  the module. Their names must be unique across bundles. An enum shown on screen is **declared**
  (an annotation on the enum), because `#labels.of(status)` learns its type only when the page
  renders and no scan can tell which enums reach a screen; the guard then requires a label for
  every constant of a declared enum, and in tests `#labels.of` refuses an undeclared one.
- **Error translations** are keyed by the error's existing code, `ep.error.<code>`
  (`ep.error.KEY_RESERVED`), in `core` or the module that owns the error (section 6).

### 3. One message source finds every bundle

`epistola-core` registers the `MessageSource`, next to the existing locale code in
`app.epistola.suite.i18n`. At startup it finds every `classpath*:i18n/*.properties` that has no
locale suffix and uses those as its bundles. Spring's own `spring.messages.basename` takes a fixed
list, and a fixed list would have to know which optional modules an installation includes. With
the scan, a module on the classpath brings its text and a module left out takes it away.

The `.properties` file without a suffix is English and complete. A key missing in another language
falls back to English, so a partly translated language shows English where it has gaps. A key
missing in English is an error: tests fail on it, and production shows the key itself rather than an
empty string.

### 4. One message format

Messages use `java.text.MessageFormat`: positional arguments (`{0}`), and `choice` for plurals
(`{0,choice,1#1 finding|1<{0} findings}`). Every message goes through the formatter, with or without
arguments (`alwaysUseMessageFormat`), so the apostrophe rule is the same everywhere: a literal `'`
is written `''`. Dutch needs that constantly ("foto''s", "pagina''s").

English and Dutch share one plural rule (one, other), so `choice` is enough. Moving to ICU
MessageFormat is the trigger for the first language whose plurals differ; the bundles would then be
rewritten once.

The editor formats the same subset (positional arguments and `choice`) with a small formatter of
its own, so a message reads the same on either side. Static JS formats nothing: its text arrives
already rendered (section 7).

### 5. The installation offers locales; a person picks one

Two installation-wide properties, beside the existing `epistola.i18n.default-locale` (the document
locale, which they do not touch):

```yaml
epistola:
  i18n:
    ui:
      locales: [en, nl] # the interface locales people may choose
      default-locale: en # for anyone who has not chosen and whose browser matches none
```

Values are BCP-47 language tags. Today they are bare languages (`en`, `nl`); a regional variant
such as `nl-BE` fits later without renaming anything, and finds its bundle the way Java does
(`_nl_BE`, then `_nl`, then English). The names match `users.ui_locale`, Spring's `LocaleResolver`
and the document setting; the `ui` segment is what tells `epistola.i18n.ui.default-locale` (the
interface) apart from `epistola.i18n.default-locale` (documents), and `docs/ui-i18n.md` says so next
to both. The switch still says "Language" to people.

- **`locales`** turns a language off without a release: an operator drops a work-in-progress
  language and nobody is offered it or served it. Each entry needs bundles on the classpath, and
  `default-locale` must be one of them; the application refuses to start otherwise, so a typo
  fails loudly. English stays the fallback for missing keys even when it is not offered.
- **`default-locale`** lets a Dutch installation start everyone in Dutch.

There is no feature toggle. A language that is offered is offered whole, with English filling its
gaps, and a toggle would be per tenant while the interface language belongs to a person, who may
work in several tenants or none (the login page).

The interface language is resolved per request, in this order, considering only offered languages:

1. **An explicit locale**, passed by the caller (an embedding host's configuration). It wins over
   every other source: the host knows its user's language. Nothing embeds the editor yet; this
   fixes the order before something does.
2. **The session's locale**, a session attribute.
3. **The browser's `Accept-Language`**, matched against the offered languages.
4. **`default-locale`.**

A person's choice is stored in **`users.ui_locale`** (a new nullable column), set by the switch in
the user menu and on the profile page. At sign-in it is copied into the session, so it follows the
person to another device. Sessions are already stored in the database (Spring Session JDBC,
`web_session`) and loaded on every request, so this costs one read per sign-in, nothing per request,
and no change to the serialized `EpistolaPrincipal`; the locale is an attribute of its own. No cookie
is needed: the server renders all text, and the editor gets its locale from `#editor-config`.

The switch is a form posting to a UI route (never `/api/**`). It writes `users.ui_locale` when a
person is signed in, and the session either way, then answers with a full page reload
(`HX-Refresh`) so no fragment or editor state is left in the old language. The login page carries
it too: a choice there goes into the session before sign-in, which survives signing in (Spring
Security keeps session attributes when it changes the session id), and a stored preference wins at
sign-in. A stored or session language that is no longer offered is skipped. The switch is hidden
when only one language is offered, and names each language in itself ("Nederlands", "English")
through Java's own `Locale.getDisplayName`, without keys.

**Signing in through an identity provider** (Keycloak or another) shows that provider's screens,
which are not ours to translate. The authorization request passes the resolved language in the
standard OIDC `ui_locales` parameter, so a person who chose Dutch signs in in Dutch where the
provider supports it. A provider's `locale` claim may fill an empty `users.ui_locale` at first
login; it never overrides a choice made in the suite. Only the local login page is ours.

This is Spring's `localeResolver` bean (the name `TenantLocaleResolver` deliberately avoids). It is
separate from `tenants.default_locale` and the render chain: a tenant's documents being Dutch says
nothing about the language of the person editing them. `<html lang>` follows the resolved locale.

### 6. Kotlin hands keys to the screen, not text

- **A `Translator`** (in `epistola-core`) wraps the message source: `t(key, vararg args)` in the
  current request's language, or in an explicit locale for REST, MCP and work done outside a request
  (an HTMX trigger sent from the background has no request to take a language from).
- **Handlers** put a `UiText` (a key and its arguments) in the model instead of a finished string,
  and the template resolves it (`#text.of(…)`, next to `#labels`). Page titles (the template's own), `"error" to …`
  entries and form errors (`FormBinder`) all go this way.
- **Navigation** labels contributed through `NavContributor` (`NavGroup.label`, `NavItem.label`)
  become keys, resolved when the menu renders.
- **`#labels.of(…)`** looks up `ep.label.<EnumSimpleName>.<CONSTANT>` for a declared enum (section 2).
  In production a missing label falls back to today's generated English, so a screen never shows a
  constant.
- **`UiText` cannot be printed by accident.** A template that writes `${error}` instead of
  `#text.of(error)` would show `UiText(key=…)`; `UiText` renders as an unmistakable marker, and the
  Dutch smoke tests fail on it.

**Errors keep their English and are translated by code.** An error already has a stable code
(see Context), so it needs no translation key of its own, and its English stays where it is
written:

```kotlin
throw ValidationException(
    field = "namespace",
    message = "The namespace '$namespace' is already taken.", // English, as today
    code = ValidationCode.CATALOG_NAMESPACE_TAKEN,
    args = listOf(namespace), // new, optional: the values a translation needs
)
```

- **English is always there**, at the throw site. REST, MCP and logs use it as today, with no bundle
  involved, so no REST `detail` changes.
- **The UI looks up `ep.error.<code>`** in the person's language
  (`ep.error.CATALOG_NAMESPACE_TAKEN=De namespace {0} is al in gebruik.`) and shows the English
  message when there is none. An error does not have to be translated before it ships.
- **`args`** carries the values separately, because a Dutch sentence cannot reuse English with the
  values already in it. An error without values needs none.
- **`GENERIC` cannot be translated**: about 80 sites share it, so the code cannot pick a message.
  Those errors stay English until a site gets a code of its own.

The same holds for the other errors the UI shows. `UiExceptionFilter` already maps known errors to a
message (validation, access denied, a value too long or not storable, a catalog release missing,
released, held or read-only) and turns everything else into "An unexpected error occurred", with the
detail in the log. The known errors are looked up by their problem type's code
(`ep.error.CATALOG_VERSION_RELEASED`), falling back to today's English; the generic message is an
ordinary key. Nothing else changes: an unexpected error shows no detail in any language, and the
messages of `require`, `check` and `error()` stay English, for logs and developers only.

**Open question:** giving a `GENERIC` site its own code changes what REST returns there, from
`VALIDATION_ERROR` to the new code. Whether that refinement may ship in a minor release, documented
as "`VALIDATION_ERROR` may be refined into a specific code", is to be decided before step 3.

### 7. Browser code gets its text from the same bundles

- **Static JS gets its text from the markup.** The server renders translated text into the element
  the script works with, as a `data-*` attribute or a server-rendered fragment, so JS owns behaviour
  and the server owns text, as everywhere else in an HTMX page. `app-shell.js` setting `'Delete'` and
  `'Cancel'` on the confirm dialog becomes buttons that `fragments/confirm-dialog.html` renders in
  the person's language. No translation catalog is shipped to the browser. Should a script ever need
  more text than markup can carry, the fallback is a static, cacheable file per language
  (`/i18n/nl.json?v=<release>`), never a catalog inlined in the page.
- **The browser's own `Intl` does the formatting.** There is no native message catalog
  (`Intl.MessageFormat` is a proposal, shipped nowhere), so the editor's lookup and `{0}` stay ours,
  but its formatter takes plural forms from `Intl.PluralRules`, and numbers and dates go through
  `Intl.NumberFormat`, `Intl.DateTimeFormat` and `Intl.RelativeTimeFormat` with the resolved locale,
  not the browser's.
- **The editor** compiles its two `.properties` files into its JS bundle at build time through a
  Vite plugin, so the dev server and embedded use need no server round trip, and the page carries
  only the locale (`"locale": "nl"` in `#editor-config`), never the text. It looks text up through
  one `t(key, ...args)` helper.
- **The component registry** (`dump-component-registry.ts`, written to `component-registry.json`
  and served by MCP's component tools) resolves the components' labels and descriptions in English
  when it is dumped, so MCP keeps receiving text, never keys.

### 8. Translators get one file

`pnpm i18n:export` writes every key of every bundle to one CSV (key, bundle, English, Dutch) that a
translator or reviewer can edit in a spreadsheet. `pnpm i18n:import` writes their changes back into
the module files. The export is for review and for catching up in bulk.

**Every pull request that adds text adds its Dutch.** A translation generated by a language model
is fine; the author reviews it against the glossary. The guard (section 9) fails a pull request
whose Dutch is incomplete.

**Dutch screens keep the suite's English terms.** Template, stencil, catalog, release, variant,
tenant and the like stay English in Dutch text ("Template publiceren", not "Sjabloon publiceren"),
matching the training, the guides on epistola.app and what customers already say. A glossary
(`docs/i18n-glossary.md`) lists which terms stay English and the Dutch for the rest, so every screen
and every generated translation uses the same words.

### 9. A key index, and a guard built on it

Checking keys only works if every use of a key can be found, so the design makes uses findable
instead of guessing at them:

- **Keys are literals where they are used**: `#{ep.quality.findings.title}` in a template,
  `UiText("ep.quality.findings.title")` or `t("ep.quality.findings.title")` in Kotlin,
  `t('ep.editor.blocks.table')` in TypeScript. A key built at runtime is allowed only through a
  declared family: enum labels (`ep.label.<Enum>.<CONSTANT>`, expanded from the declared enums'
  constants), error translations (`ep.error.<code>`, expanded from `ValidationCode` and the problem
  types), and families a module declares in one place, with the values they expand to.
- **One indexer** reads every bundle and every source (Thymeleaf through its own parser rather than
  a regular expression, Kotlin and TypeScript at their `UiText`, `t` and `#{…}` call sites) and builds
  an index: each key, where it is defined, in which languages, and every file and line that uses it.
- **`pnpm i18n:report`** writes that index as a report: per key its definition and uses, keys used
  but not defined, keys defined but unused, Dutch missing per bundle, and calls the indexer could
  not read as a literal.
- **The guard** in `modules/guards` asserts on the same index, so the report and the guard never
  disagree:
  - English has every key used, and no language has a key English lacks;
  - every **finished** language has every key. Dutch is finished from the start: its bundles begin
    empty and every pull request brings its Dutch (section 8), so there is nothing to count down
    and no stored count for parallel pull requests to fight over. A future language still being
    written is listed as unfinished, reported but not enforced, and kept from people by `locales`;
  - every key starts with `ep.` and its bundle's name (or is an `ep.label.` or `ep.error.` key), and
    no key is defined twice;
  - every `ep.error.` key names a code or problem type that exists; error translations are optional,
    since English comes from the throw site, and the report lists the codes without Dutch;
  - every key is used, and every key used is defined;
  - every key at a call site is a literal or belongs to a declared family;
  - no message holds a single `'`;
  - no template holds bare text, ratcheted: an allow-list of today's offenders that may only
    shrink, as `DriftRatchetTest` does for logging.

Tests run in English, so the existing assertions on English text keep working. Each section of the
UI gets a Dutch smoke test that fails if an unresolved key is shown, and each translated REST error
gets a test that its English `detail` is unchanged.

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
- **A feature toggle for Dutch.** Rejected: toggles are per tenant, the interface language is per
  person, and the login page has no tenant. The `locales` property turns a language off for a
  whole installation, which is what an operator needs.
- **Hiding Dutch until it is complete.** Rejected: English filling the gaps is acceptable, and the
  `locales` property removes a language that is not.
- **Naming the properties `languages` and `default-language`.** Rejected: the values may become
  regional variants, a property cannot be renamed once shipped without a break, and the rest of
  the suite (the column, Spring, the document setting) already says locale.
- **The interface language from the tenant.** Rejected: a tenant's default locale is the language of
  its documents, and people in one tenant may read different languages.
- **Localizing REST and MCP.** Deferred, see section 1. Additive when wanted.
- **Overriding messages per installation.** Rejected: every key would become a stable surface.
- **Translating the suite's own terms into Dutch** ("sjabloon" for template). Rejected: training,
  guides and customers use the English terms, and a screen that differs from all of them confuses
  more than it helps.
- **A translation key per error.** Rejected: errors already have codes, and English at the throw
  site keeps REST unchanged and lets an error ship untranslated.
- **A catalog of browser text inlined in each page** (a JSON block). Rejected: it repeats the
  catalog on every page and moves text ownership into JS; rendering text into the markup keeps it on
  the server.
- **A language cookie.** Rejected: sessions are already in the database and loaded per request, the
  server renders all text, and the editor gets its locale from its configuration, so a cookie would
  only duplicate the session.
- **Detecting keys with regular expressions.** Rejected: runtime-built keys and HTML make the result
  unreliable, and a guard that raises false alarms gets ignored. Literal keys and declared families
  make every use findable.

## Consequences

- **Every change that shows text adds it twice**, in English and Dutch (generated Dutch is fine),
  and the guard refuses a pull request whose Dutch is incomplete. That includes outside
  contributors.
- **Partly translated screens are visible** while modules are still being converted: a converted
  module is fully Dutch, an unconverted one still English. Most Dutch users have a Dutch browser, so
  they see that mix as soon as the first bundles ship. An operator who does not want that drops `nl`
  from `locales`.
- **The Dutch help page can drift** from the English one; nothing checks that the copy keeps up.
  That is the price of keeping prose out of keys.
- **`users` gains a nullable column.** It is additive; an older release ignores it, so the
  migration is rollback-compatible.
- **Two configuration properties are added**, documented in `docs/ui-i18n.md` and the Helm chart.
  Adding them is additive; renaming them later would be a break.
- **No other stable surface changes.** REST and MCP text stays English and unchanged, and the stored
  content of catalogs is untouched.
- **`NavContributor` changes shape.** It is an SPI inside the suite, used by its own modules only;
  every contributor moves to keys in the same change.
- **Dutch runs 15–30% longer**, and its long compound words overflow buttons, tabs and table
  headers. Layout needs a pass, not only the text. Its first step is CSS `hyphens: auto` in the
  design system, which lets the browser break compound words with its own dictionary; it works only
  because `<html lang>` is right.
- **Errors get `args` where they carry values.** About 230 coded sites can be translated by adding
  `args` and a Dutch message; until then they show English. The about 80 `GENERIC` sites stay
  English until they get codes of their own, which waits on the open question in section 6.

## Delivery

Estimated at 35–55 person-days of hand work. The extraction is mechanical and suits a language model
(Sonnet-class) working module by module, with the key index and the guard as the check on its work;
the pilot measures how much that saves before the rest is planned.

| Step | What                                                                                                                                                                                                                                                                                                           | Days  |
| ---- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----- |
| 1    | Foundation and pilot: message source, `Translator`, `UiText`, locale resolver with the two properties and the session locale, the switch, `common` bundle, the glossary; the key indexer, `pnpm i18n:report` and the guard with its bare-text ratchet; `<html lang>`; `epistola-quality` translated end to end | 8–11  |
| 2    | `users.ui_locale`, once the pilot has settled the design, and the rest of the templates, per module, with their Dutch; the Dutch help page                                                                                                                                                                     | 10–15 |
| 3    | Kotlin text, navigation labels, `args` and Dutch for coded errors and the known domain errors                                                                                                                                                                                                                  | 5–8   |
| 4    | Static JS text moved into the markup, piloted on `epistola-support-requests`                                                                                                                                                                                                                                   | 1–2   |
| 5    | The editor: `t()`, the Vite plugin, registry labels (dumped in English for MCP), shortcuts, the walkthrough                                                                                                                                                                                                    | 8–12  |
| 6    | The export and import commands; a review of all Dutch against the glossary                                                                                                                                                                                                                                     | 2–3   |
| 7    | Layout pass and the Dutch smoke tests                                                                                                                                                                                                                                                                          | 4–6   |

`epistola-quality` is the pilot because it is small (five templates), alpha, and still exercises
enum labels, validation errors and a plural (`Page 1 of 3 (42 findings)`). The pilot keeps the
choice in the session only: a migration is permanent, so the column waits until the design holds.
The glossary comes first because every generated translation depends on it. Steps 2 to 5 can run in
parallel once step 1 has landed.

## As built (pilot and rollout)

The foundation and the `epistola-quality` pilot landed in #1474, the rest of the server-rendered
interface in #1475. Where the build differs from the decision above, or settles what it left open:

- **Page titles come from the page template.** The shell and the boosted layout take the browser tab's
  title from the content template's own `title` fragment, written next to its heading, so a handler sets
  no title and needs no `Translator` for it. The shell's form error (`globalFormError`) is a `UiText`
  like everything else a view model shows, translated only at the edge (templates through `#text.of`,
  `ErrorTexts`). Guards refuse a `"pageTitle"` in a model, a `Translator` default parameter, a
  `Translator` held by a data class, and a `Translator` held outside the allow-list of edge classes
  (`I18nFindings.TRANSLATOR_EDGES`: the dialects, `ErrorTexts`, the exception filter, the nav aggregator
  and the handlers that build a JSON body a script shows); an entry that no longer needs it fails.
- **Form and handler errors are `UiText`.** `FormData` errors, `globalFormError`, `dialogFormError`
  and the error values pages show carry `UiText`; the form binder names the field by the key of the
  label the form shows ("Tenant-ID is verplicht").
- **The UI exception filter's own messages are ordinary keys** (`ep.app.error.*`), because several of
  them share one problem code (`FORBIDDEN`, `BAD_REQUEST`) and a code lookup could not tell them apart.
  The catalog errors are looked up by their problem-type code, as section 6 says.
- **Enum labels can carry an explanation**: `ep.label.<Enum>.<CONSTANT>.explanation`, read with
  `#labels.explain`. One helper (`EnumLabels`) implements the label key for every caller.
- **Undeclared enums are not refused in tests.** `#labels.of` falls back to the humanised English
  for an enum that is not `@ShownOnScreen`, in tests as in production; the guard checks that every
  constant of a declared enum has a label in every finished language.
- **The words global scripts say** (about twenty: confirm and delete defaults, request failed,
  forbidden, copy results) are rendered by the shell as `data-*` attributes on one element
  (`#ep-ui-texts`), already translated, and read with `window.epistolaText`. Text tied to one element
  travels on that element, as section 7 says; these have no element of their own. No catalog of keys
  reaches the browser.
- **Locales match by language** when the tag is not exact: `nl-NL` finds the offered `nl`, for every
  source the resolver reads.
- **The public interactive form** speaks the language the generation request names
  (`interactive.locale`), else the tenant's default locale, both matched by language, and only then
  the normal chain.
- **The help page** is chosen per locale (`help.html`, `help_nl.html`); a guard keeps the two in step
  by their test ids and fragments.
- **Key names have a shape**, enforced by the guard: `ep.<bundle>.<area>.<purpose>`, kebab-case, no
  segment over four words, no numbered or repeated segment, at most 80 characters; generic words used
  by several bundles live in `ep.common.*`.
- **Finished languages are data**: every language with a bundle, except those listed in
  `modules/guards/src/test/resources/i18n-unfinished-languages.txt`.
- **A key-shaped string literal in Kotlin counts as a use**, so a key kept alive only by a stale
  literal is not reported as unused.
- **Still English on a Dutch page**, as `docs/ui-i18n.md` lists: the template, theme and stencil
  editors and the JSON they read (the editor step), the changelog content, code-less domain exception
  messages, what the support connection records about its own work, and REST, MCP and logs.
