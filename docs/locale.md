# Locale

> **TL;DR** — Every render resolves one effective **BCP-47 locale** through a
> three-step chain: **variant attribute → tenant default → app default**. That
> locale drives the `$formatDate` / `$formatLocaleNumber` expression functions
> (month/weekday names, decimal & grouping separators) and is the PDF's
> document language (`/Lang`, read by screen readers). The **same chain feeds
> both the editor preview and the PDF renderer**, so what you see in the editor
> is what the document produces.

## The locale chain

`TenantLocaleResolver`
(`modules/epistola-core/.../i18n/TenantLocaleResolver.kt`) is the single seam
that resolves the effective locale. Resolution order, first non-blank wins:

| #   | Source                                                         | Where it's set                                                         | Scope                |
| --- | -------------------------------------------------------------- | ---------------------------------------------------------------------- | -------------------- |
| 1   | Variant attribute `system.locale` (preferred) or bare `locale` | The variant's attributes                                               | Per template variant |
| 2   | `tenants.default_locale`                                       | Tenant **Defaults** page (`/tenants/{id}/defaults`)                    | Per tenant           |
| 3   | `epistola.i18n.default-locale`                                 | `application.yaml` (bound via `LocaleProperties`), default **`en-US`** | Whole installation   |

```kotlin
// TenantLocaleResolver — the variant-aware chain
fun resolve(tenant: Tenant, variantAttributes: Map<String, String>): String =
    variantAttributes["system.locale"].nullIfBlank()
        ?: variantAttributes["locale"].nullIfBlank()
        ?: tenant.defaultLocale
        ?: properties.defaultLocale
```

The resolver also exposes `resolveLocale(...)`, which wraps the result in
`Locale.forLanguageTag(...)` for the Java formatters. Unparseable tags yield
`Locale.ROOT`, so the boundary stays string-typed and the conversion is local
to each call site.

> The resolver is deliberately **not** named `LocaleResolver`: the lowercase
> bean name `localeResolver` collides with Spring MVC's own
> `org.springframework.web.servlet.LocaleResolver`, which the framework looks up
> by that exact name.

### Why variants?

Language and brand splits are modelled as **variants**, so locale lives on the
variant. Set `system.locale = "nl-NL"` on a variant and that variant renders
Dutch month names, `1.234,56` grouping, etc., while other variants of the same
template stay on the tenant/app default. The catalog-qualified `system.locale`
key is the recommended form (per `AttributeValidation`); the bare `locale` key
is accepted as a fallback.

### Setting the tenant default

The **Defaults** page (`Settings → Defaults`, `DefaultsHandler` at
`/tenants/{tenantId}/defaults`) lets a tenant override the app default. The
submitted value is validated against the `system.bcp-47` code list — you pick
from a curated list rather than typing a free-form tag, so typos can't reach
the column. A `NULL` column means "use the app default".

## How locale reaches the editor (preview)

```
DocumentTemplateHandler.editor()
  → localeResolver.resolve(tenant, variantAttributes)      // the chain
  → templates/editor.html: window.EPISTOLA_LOCALE = "<resolved>"
  → mountEditor({ locale })  →  EditorEngine.locale
  → evaluateExpression(expr, data, locale)                 // inline chips
  → <ep-expression-dialog>.locale                          // dialog preview + format examples
```

`EditorEngine.locale` threads into every expression evaluation: the inline
expression chips (`ExpressionNodeView`), the inspector's condition/loop fields,
and the stencil parameter-binding dialogs. The expression dialog uses it both
for the **live preview** and for the **format-dropdown example labels** (so a
Dutch session sees `Decimal, grouped (1.234,50)` and `EEEE MMMM d yyyy
(maandag januari 15 2024)`).

`DEFAULT_LOCALE = 'en-US'` in `engine/locale.ts` is a fallback **only** for
contexts without a host page wiring a locale (vitest specs, standalone embeds).
Production always receives the server-resolved value.

## How locale reaches PDF generation

```
DocumentGenerationExecutor / preview handlers
  → localeResolver.resolveLocale(tenant, variant.attributes)   // the chain
  → GenerationService.renderPdf(..., locale)
  → DirectPdfRenderer.render(..., locale)
  → CompositeExpressionEvaluator.forLocale(locale)             // render-scoped
  → JsonataEvaluator(locale, timeZone)
```

`forLocale(locale, timeZone)` builds a render-scoped evaluator: it re-creates
only the `JsonataEvaluator` (the simple-path evaluator is reused) and
returns `this` unchanged for the default English / `Europe/Amsterdam` path, so
the untouched case allocates nothing.

| Default           | Value              | Defined in                                 |
| ----------------- | ------------------ | ------------------------------------------ |
| Renderer locale   | `Locale.ENGLISH`   | `SystemParameters.DEFAULT_LOCALE`          |
| Renderer timezone | `Europe/Amsterdam` | `SystemParameters.DEFAULT_RENDER_TIMEZONE` |
| Editor locale     | `'en-US'`          | `engine/locale.ts` `DEFAULT_LOCALE`        |

## The locale-aware expression functions

Two custom JSONata functions exist on **both** sides — editor
(`engine/resolve-expression.ts`) and renderer (`JsonataEvaluator.kt`) — and both
take the resolved locale. The picture/pattern supplies the _shape_; the locale
supplies the _characters_.

### `$formatDate(value, pattern)`

Formats an ISO date/datetime string. Accepts plain dates (`2024-01-15`), local
datetimes (`2024-01-15T14:30:00`), UTC (`…Z`) and offset (`…+02:00`) datetimes.

| Token                               | Meaning                     | Locale-dependent?          |
| ----------------------------------- | --------------------------- | -------------------------- |
| `EEEE` / `EEE`                      | Weekday name (full / short) | **Yes**                    |
| `MMMM` / `MMM`                      | Month name (full / short)   | **Yes**                    |
| `yyyy` `MM` `dd` `d` `HH` `mm` `ss` | Numeric year/month/day/time | No — same in every culture |

Numeric tokens are locale-agnostic **by design** so the day-month order is
whatever the picture says, not the culture's — `dd-MM-yyyy` is always
`15-01-2024`. Only name tokens localize: `EEEE MMMM d yyyy` →
`Monday January 15 2024` (en-US) / `maandag januari 15 2024` (nl-NL).

> The **renderer** side accepts the full Java `DateTimeFormatter` pattern spec;
> the **editor** preview implements the token subset in the table above. A
> pattern using a token outside that subset renders correctly in the PDF but
> may show the literal token in the editor preview.

### `$formatLocaleNumber(value, picture)`

Locale-aware number formatting with a `DecimalFormat`-style picture.
Deliberately **separate** from JSONata's built-in `$formatNumber` (which is
locale-agnostic per the XPath 3 spec) — opt in to localized output with
`$formatLocaleNumber`.

| Picture char | Meaning                                             |
| ------------ | --------------------------------------------------- |
| `0` / `#`    | Digit (zero-padded / optional)                      |
| `,`          | Grouping separator → locale's grouping char         |
| `.`          | Decimal separator → locale's decimal char           |
| `;`          | Separator between positive and negative subpatterns |
| `%`          | Percent (×100, appends locale's percent sign)       |
| `‰`          | Per-mille (×1000)                                   |
| other        | Literal, emitted verbatim around the digit block    |

```
$formatLocaleNumber(1234.56, '#,##0.00')   → "1.234,56"  (nl-NL)  /  "1,234.56"  (en-US)
$formatLocaleNumber(0.21,    '0.0%')        → "21,0%"     (nl-NL)  /  "21.0%"     (en-US)
```

**Rounding is `HALF_EVEN`** (banker's rounding) on both sides — that's Java
`DecimalFormat`'s default, and the editor pins `Intl.NumberFormat`'s
`roundingMode: 'halfEven'` to match it. So `8.5` with `'#,##0'` renders `8` in
both the preview and the PDF (not `9`). Scientific notation and XSLT-only
options are out of scope — use the W3C `$formatNumber` for those.

## Editor ↔ PDF parity

The whole point of routing one resolved locale through both surfaces is that
the inline preview matches the generated document. Setting `system.locale =
"nl-NL"` on a variant yields **"04 april 2026"** and **`1.234,56`** in both the
editor chip and the PDF.

The one intentional difference is **time-of-day**: the editor previews
datetimes in **UTC**, while the renderer uses the configured render timezone
(`Europe/Amsterdam` by default). Date-only patterns are unaffected.

## Interface language

The interface is available in English and Dutch (ADR 0057): every page, dialog and menu of the application is
translated, including the support, audit and version-check modules. The choice lives in the session only; a stored
per-user choice (`users.ui_locale`) comes later.

Everything above is the language of a **document**. The language of the **interface** (labels, buttons,
messages) is a separate setting that never reads `tenants.default_locale` or `epistola.i18n.default-locale`: a
tenant's documents being Dutch says nothing about the language of the person editing them.

```yaml
epistola:
  i18n:
    ui:
      locales: [en, nl] # the interface languages people may choose
      default-locale: en # for anyone who has not chosen and whose browser matches none
```

| Property                          | Default    | Effect                                                                                                                                                                              |
| --------------------------------- | ---------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `epistola.i18n.ui.locales`        | `[en, nl]` | The languages offered. Dropping one turns it off without a release: nobody is offered or served it. Each entry needs bundles on the classpath, or the application refuses to start. |
| `epistola.i18n.ui.default-locale` | `en`       | The language of anyone who has not chosen and whose browser matches none. Must be one of `locales`. A Dutch installation sets `nl`.                                                 |

On the Helm chart, set them through `config.env`: `EPISTOLA_I18N_UI_LOCALES` (comma separated) and
`EPISTOLA_I18N_UI_DEFAULT_LOCALE`. The chart has no dedicated values for them, as it has none for the
document locale either.

**Resolution order** (`UiLocaleResolver`, Spring's `localeResolver` bean), considering only offered languages:

1. an explicit locale a caller put on the request (the seam for an embedding host; nothing sets it yet);
2. the session's locale, written by the language switch (`POST /ui/locale`, in the user menu and on the login page);
3. the browser's `Accept-Language`, matched against the offered languages;
4. `epistola.i18n.ui.default-locale`.

A language that is no longer offered is skipped. The switch is hidden when only one language is offered, and names
each language in itself. `<html lang>` follows the resolved language.

**Where the text lives.** Each module owns `src/main/resources/i18n/<bundle>.properties` (English, complete) and
`<bundle>_nl.properties`; one message source finds every bundle on the classpath. Messages are
`java.text.MessageFormat` (a literal apostrophe is written `''`, plurals use `choice`). Keys start with
`ep.<bundle>.`; enum labels are `ep.label.<Enum>.<CONSTANT>` and error translations `ep.error.<code>`. The guard
`I18nKeysTest` and `pnpm i18n:report` check them ([`.agents/rules/i18n.md`](../.agents/rules/i18n.md)); the words
to use in Dutch are in the [interface glossary](i18n-glossary.md).

**Keys name what a text is for**: `ep.<bundle>.<area>.<purpose>` (`ep.version-check.sharing.off-version`), in short
kebab-case segments; a word several modules share lives in `ep.common.*`. `I18nKeysTest` rejects a name that is a
sentence, ends in a number or repeats a segment.

**Texts for scripts.** Static scripts do not hold words. The shell writes the ones they say as data attributes on
the hidden element `#ep-ui-texts` (`ep.app.js.*`, `layout/shell.html`), and scripts read them with
`window.epistolaText(name, fallback)`; the English in a script is only the fallback for a page without the element.

**REST, MCP, logs and catalog content stay English.** An error keeps its English where it is thrown; the UI
looks up `ep.error.<code>` in the person's language and shows the English when there is none.

### What is still English on a Dutch page

A Dutch session shows English for:

- the template, theme and stencil editors (ADR 0057 leaves the editor module to its own pull request): the editor
  panels, the quality panel inside the editor, the editor's save-conflict prompts and the JSON `detail` texts the
  editor script shows;
- the changelog content (release notes are written in English);
- messages of code-less domain exceptions and of `GENERIC` validation sites, which are shown as they are thrown
  (a coded error is translated through `ep.error.<code>` when that exists);
- what the support connection records about its own work, which is diagnostic data: the last error of a check,
  the reason a sync or a usage report was skipped, and the system notes on a support request;
- REST, MCP and log text, by design.

The public form (`/forms/{id}`) speaks the language of the form (`interactive.locale`), else the tenant's default
locale, matched by language to an offered one; only the editor behind its data form (`data-form.js`) is not translated yet.

A language tag matches an offered language exactly first, then by language: `nl-NL` is served by `nl`.

## See also

- [`docs/generation.md`](generation.md) — PDF render pipeline
- [`docs/attributes.md`](attributes.md) — variant attributes (`system.*`)
- [`docs/code-lists.md`](code-lists.md) — the `system.bcp-47` code list backing locale validation
- [`docs/fonts.md`](fonts.md) — the other cross-surface render capability
- [`docs/i18n-glossary.md`](i18n-glossary.md) — the Dutch words of the interface
