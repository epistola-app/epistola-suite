# Interface language (UI i18n)

> **TL;DR** — The application's screens are available in English and Dutch (ADR 0057). The person
> reading them picks the language; it lives in their session and is matched against the languages
> the installation offers. Each module owns its text in `i18n/<bundle>.properties` and
> `_nl.properties`; templates and handlers refer to keys, and a guard keeps every English key paired
> with its Dutch. This is the language of the **interface** only — the language a **document** is
> generated in is a separate chain, described in [`locale.md`](locale.md).

## Two languages, two settings

|                 | The interface (this page)                                     | A document ([`locale.md`](locale.md))                    |
| --------------- | ------------------------------------------------------------- | -------------------------------------------------------- |
| What it governs | Labels, buttons, messages and errors on screen                | Dates, numbers and the `/Lang` of a generated PDF        |
| Who chooses     | The person reading the screen                                 | The template author and the tenant                       |
| Resolved from   | Session → browser `Accept-Language` → installation default    | Variant `system.locale` → tenant default → app default   |
| Settings        | `epistola.i18n.ui.locales`, `epistola.i18n.ui.default-locale` | `tenants.default_locale`, `epistola.i18n.default-locale` |
| Languages       | English and Dutch, the ones a bundle exists for               | Any BCP-47 tag in the `system.bcp-47` code list          |
| Code            | `UiLocaleResolver`, `Translator`, `UiText`                    | `TenantLocaleResolver`, the expression evaluators        |

Neither reads the other: a tenant whose documents are Dutch says nothing about the language of the
person editing them, and a Dutch screen does not make a document Dutch.

## Configuration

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

## How the language is chosen

`UiLocaleResolver` (Spring's `localeResolver` bean) considers only offered languages, in this order:

1. an explicit locale a caller put on the request (the seam for an embedding host; nothing sets it yet);
2. the session's locale, written by the language switch (`POST /ui/locale`, in the user menu and on the
   login page);
3. the browser's `Accept-Language`, matched against the offered languages;
4. `epistola.i18n.ui.default-locale`.

A tag matches an offered language exactly first, then by language: `nl-NL` is served by `nl`. A language
that is no longer offered is skipped. The switch is hidden when only one language is offered, and names each
language in itself. `<html lang>` follows the resolved language.

The choice lives in the session only; a stored per-user choice (`users.ui_locale`) comes later. The switch
is a form post protected by the CSRF token like any other (`LocaleSwitchCsrfIT`), and reloads the page.

The public form (`/forms/{id}`) speaks the language of the form (`interactive.locale`), else the tenant's
default locale, matched by language to an offered one.

## Where the text lives

Each module owns `src/main/resources/i18n/<bundle>.properties` (English, complete, the fallback) and
`<bundle>_nl.properties`; one message source (`EpistolaMessageSource`) finds every bundle on the classpath.

- **Keys** start with `ep.<bundle>.` and name what a text is for, not its English:
  `ep.<bundle>.<area>.<purpose>` (`ep.version-check.sharing.off-version`), in short kebab-case segments. A
  word several modules share (save, cancel, name) lives in `ep.common.*`. Enum labels are
  `ep.label.<Enum>.<CONSTANT>`, error translations `ep.error.<code>`. Keys are internal and may be renamed.
- **Messages** are `java.text.MessageFormat`: a literal apostrophe is written `''`, a plural is
  `{0,choice,1#1 finding|1<{0} findings}`, and a number `{0,number,#,##0}`,
  formatted in the language of the page. A day goes in as a plain `{0}` with `UiText.day(date)`; a time
  with a clock never goes into a message (see "Numbers, dates and times on screen" below).
- **Dutch** follows the [interface glossary](i18n-glossary.md): template, stencil, catalog, release, variant
  and tenant stay English; every other concept is translated, informally ("je"). Every English key still has
  a Dutch entry, also where the words are the same.

## Writing interface text

**In a template**, refer to a key: `th:text="#{ep.quality.list.title}"`, and `th:placeholder`,
`th:aria-label` or `th:title` for attributes. The English left inside the element is only a design-time
default. A template holds no bare text. The browser tab's title is the page's own: a
`<title th:fragment="title" th:text="#{ep.quality.list.page-title}">` as the first child of `<body>`, next
to the heading, taking its arguments from the model (`#{ep.app.stencils.epistola(${stencil.name})}`). The
shell and the boosted layout read it; a page without one shows "Epistola".

**In a handler**, put a `UiText` in the model — a key and its arguments, not yet translated — and the
template writes it with `#text.of(x)`. A view model or builder returns `UiText` and never holds a
`Translator`; text is translated at the edge only, where the page's locale is known. The shell's form error
(`globalFormError`), the nav indicator and the workspace crumb are `UiText` as well. A handler holds a
`Translator` only to build a JSON body a script shows, where no template resolves it; those classes are on
the allow-list `I18nFindings.TRANSLATOR_EDGES`, which can only shrink.

**An enum on screen** is annotated `@ShownOnScreen`, gets `ep.label.<Enum>.<CONSTANT>` in both languages, and
is written with `#labels.of(x)`; a longer text beside it (a tooltip) is
`ep.label.<Enum>.<CONSTANT>.explanation`, read with `#labels.explain(x)`. A missing label falls back to the
humanised English, never the constant.

**Errors keep their English where they are thrown.** REST and MCP show that English. The UI looks up
`ep.error.<code>` in the page's language (`ErrorTexts`) and shows the English when there is none, so a new
error needs no key to work, only to be Dutch. A `GENERIC` validation code cannot be translated. Form fields
are named by their label key (`FormBinder`).

**Nav labels** (`NavGroup.label`, `NavItem.label`) are keys, resolved when the menu renders.

**Static scripts** hold no words. The shell writes the ones they say as data attributes on the hidden
element `#ep-ui-texts` (`ep.app.js.*`, `layout/shell.html`), and scripts read them with
`window.epistolaText(name, fallback)`; the English in a script is only the fallback for a page without the
element.

## Numbers, dates and times on screen

- Numbers follow the page's language: `#numbers.formatDecimal` writes `1,5 KB` on a Dutch page, and
  `{0,number}` in a message groups as `12.345`.
- **Every time is shown in the reader's time zone**
  ([ADR 0058](adr/0058-times-on-screen-in-the-browsers-time-zone.md)). A template never formats a time
  itself; it writes the value with `ep:time`, and the server puts it on the page in UTC with its label:

  ```html
  <span ep:time="${release.publishedAt}">2026-11-30 12:05</span>
  <span ep:time="${node.joinedAt}" ep:time-format="datetime-seconds">…</span>
  <span ep:time-title="${node.lastSeenAt}" th:text="${node.name}">node-1</span>
  ```

  `local-time.js`, loaded by the shell and the public form, rewrites each one in the browser's zone and
  the page's language, on load and after every HTMX swap, and keeps the UTC time in the tooltip.
  `ep:time-title` does the same for a tooltip.

- **The shapes** are `TimeFormat`'s: `datetime` (`yyyy-MM-dd HH:mm`, the default),
  `datetime-seconds`, `date`, `time`, `time-millis`, `day-month` (`30 Nov 2026`), `long`, `month` and
  `month-name`. The ISO shapes read the same in both languages; the ones that spell a month follow the
  language.
- **A day is not an instant.** A `LocalDate` (a statistics month, a support end date) is written as it
  is, in a date-only shape, and the script leaves it alone. In a sentence a handler builds, a day is
  `UiText.day(date)`, spelled `d MMM yyyy` in the reader's language.
- **A time inside a sentence** goes through `epistola-web/time :: in-sentence`, with the sentence
  resolved around a marker so its key stays a literal:
  `~{epistola-web/time :: in-sentence(#{ep.support.overview.set-up-on(${#text.timeMarker})}, ${o.decidedAt}, 'day-month')}`.
  The marker is a private-use character, so no one's name or text can hold it.
  A sentence a handler builds is a `TimedText`: the `UiText`, with `TimedText.AT` as the time's
  argument, and the time itself, together. The page writes it with
  `~{epistola-web/time :: timed(${row.usage}, 'datetime')}`; `#text.of` refuses a text that carries the
  marker, which would otherwise show it.
- **A typed-in time** is read in the browser's zone: a form carries
  `<input type="hidden" name="tz" data-browser-tz>`, which the script fills, and the handler reads it
  with `BrowserZone.of` (UTC when it names none).
- `ScreenTimeUsageTest` refuses `#temporals`, `#dates` and `#calendars` in a template and a
  `DateTimeFormatter` pattern in UI code. A moment passed to a message as an argument
  (`#{key(${run.at})}`) would print unconverted, and no template guard can see its type; in tests the
  message source refuses one (`ScreenTimeMessageArguments` in `modules/testing`), so the page fails
  where it renders. `LocalTimeFormatsUiTest` holds every shape the script writes to the server's.

## Checking it

- **`I18nKeysTest`** (`modules/guards`) fails the build when an English key has no Dutch, a key is used but
  not defined or defined but not used, a key does not start `ep.<bundle>.` or has the wrong shape, a message
  holds a single `'`, a template holds bare text, or a view model holds a `Translator`. The rules and their
  reasons are in the rule card [`.agents/rules/i18n.md`](../.agents/rules/i18n.md).
- **`pnpm i18n:report`** writes the same index as a report (`modules/guards/build/reports/i18n/report.md`):
  every key, where it is used, and what is missing.
- **Dutch smoke tests** render pages in a Dutch session (`DutchSmokeSupport` in `apps/epistola`'s tests)
  and assert Dutch words, no English ones, and no key or `⟦untranslated:…⟧` marker on the page.

**Adding a language** means a `_<tag>.properties` next to every bundle and the tag in
`epistola.i18n.ui.locales`. While it is being written, list it in
`modules/guards/src/test/resources/i18n-unfinished-languages.txt`: the guard then reports its gaps instead of
failing, and an installation keeps it from people by leaving it out of `locales`.

## What is still English on a Dutch page

- the template, theme and stencil editors (ADR 0057 leaves the editor module to its own pull request): the
  editor panels, the quality panel inside the editor, the editor's save-conflict prompts and the JSON
  `detail` texts the editor script shows, and the editor behind the public form's data form (`data-form.js`);
- the changelog content (release notes are written in English);
- messages of code-less domain exceptions and of `GENERIC` validation sites, which are shown as they are
  thrown (a coded error is translated through `ep.error.<code>` when that exists);
- what the support connection records about its own work, which is diagnostic data: the last error of a
  check, the reason a sync or a usage report was skipped, and the system notes on a support request;
- REST, MCP and log text, and catalog content, by design.

## See also

- [ADR 0057](adr/0057-localizing-the-user-interface.md) — the decision, and how it was built
- [`docs/i18n-glossary.md`](i18n-glossary.md) — the Dutch words of the interface
- [`docs/locale.md`](locale.md) — the language of a document
- [`.agents/rules/i18n.md`](../.agents/rules/i18n.md) — the rules, as agents read them
