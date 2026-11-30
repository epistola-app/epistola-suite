# ADR 0058: Times on screen in the browser's time zone

- **Status:** Proposed (2026-11-30)
- **Date:** 2026-11-30
- **Deciders:** Epistola team
- **Tags:** ui, i18n, time
- **Related:** [ADR 0057](0057-localizing-the-user-interface.md) and
  [`docs/ui-i18n.md`](../ui-i18n.md) (the interface language, whose language this formats in);
  [`docs/locale.md`](../locale.md) (the render time zone of a document, which this ADR leaves
  alone); [`docs/clock.md`](../clock.md)

## Context

The screens show a time in three different zones, depending on the page:

- **UTC, labelled.** 42 of the 106 `#temporals.format` calls in 43 templates pass `'UTC'`, and 19
  messages exist only to add the label (`ep.support.connection.utc` and its siblings are `{0} UTC`).
- **Unlabelled.** The other calls pass no zone. An `OffsetDateTime` prints in the offset it came
  with, an `Instant` in the server's zone; both are UTC in practice, but nothing says so.
- **The browser's.** The logs and audit pages send the browser's zone as a `?tz=` query parameter
  to read their `datetime-local` filters, and the logs page and the public form rewrite their times
  in the browser with `Intl.DateTimeFormat`, each with its own script.

Of the 106 calls, 90 write text and 16 a `title` tooltip; none is in an `<option>`. Five messages put
a time inside a sentence ("Published {0}", "Set up for this tenant on {0}."). A few times are
formatted in Kotlin: the "last used" line of a live release (`PublishLiveChoice`), the token claims
on the profile page and the support sharing pause. A key's expiry date is read as the start of that
day in UTC.

Someone in Amsterdam who reads `2026-11-30 13:05` cannot tell whether that was an hour ago or now.
Every value behind these times is an instant (186 `OffsetDateTime` and 56 `Instant` timestamp
fields), so the zone it is shown in is a choice the screen makes, and it should make one choice.

**Decided:** every time on screen is shown in the time zone of the browser it is shown in. Not the
server's, not UTC, not a zone chosen per tenant.

The question this ADR answers is how. The browser sends its language with every request
(`Accept-Language`), but no header carries its time zone: there is no standard one and no shipped
client hint. Only script running in the page knows it, through
`Intl.DateTimeFormat().resolvedOptions().timeZone`.

## Options

### A. The server writes UTC, the browser formats it

Every time leaves the server as the instant in UTC: `<time datetime="2026-11-30T12:05:00Z">` with
labelled UTC text inside. One static script rewrites every such element in the browser's zone and
the page's language, when the page loads and after every HTMX swap.

- No state anywhere: the zone is never sent to the server, so it is never missing or stale, and the
  first page a browser ever loads, the public form a citizen opens once included, is right.
- The server's output does not depend on who reads it: a handler test asserts fixed UTC text, and a
  shared cache could serve the page to anyone.
- Without script the page still reads correctly: UTC, labelled.
- Only a time that is an element of its own, or an attribute the script knows, can be rewritten.
  The 19 `{0} UTC` messages go: the element carries the label. The five sentences need the time cut
  out as an element (see the decision). The few times built in Kotlin come back to the template as
  instants.
- The page shows UTC for a moment, until the script runs.
- A typed-in time still needs the zone sent with the form, as the logs and audit filters do now.

### B. The browser keeps its zone in a cookie, the server formats

The page's script writes the browser's zone to a first-party cookie (`ep-tz`); a resolver reads it
on each request, and the server formats every time in it.

- Sentences, tooltips and text built in Kotlin keep working: they receive the time already shifted.
- A typed-in time is read in the same zone, so `?tz=` goes.
- The server only learns the zone from the second request on. The first page a browser loads shows
  UTC, and a citizen who opens the public form once only ever sees that first page, so the browser
  has to rewrite it anyway; the server then carries two mechanisms.
- A cookie and a resolver hold a copy of what the browser knows, which goes stale for a page after
  someone changes zone, and the server's output now varies per reader.

### C. Keep the zone in the session

The page's script posts the browser's zone once, the server keeps it in the session and formats
with it. It has B's first-page problem and adds a CSRF-protected write on every new session, for a
value nobody chooses: the browser reports it, and the session would only hold a copy.

## Decision

**A.** The server writes every time in UTC, and one script shows it in the browser's zone.

- **The server.** A Thymeleaf attribute processor, next to `#text` and `#labels`, writes a time:

  ```html
  <time ep:time="${row.createdAt}">2026-11-30 12:05</time>
  <span ep:time-title="${node.lastSeenAt}">…</span>
  ```

  `ep:time` fills in `datetime="…Z"` and the UTC text with its label; `ep:time-format` picks one of
  the formats in use today (`yyyy-MM-dd HH:mm` by default, with seconds, date only, time only, and
  the day-month forms that spell a month). `ep:time-title` does the same for a tooltip. A
  `LocalDate` is a day, not an instant: it is written as it is and the script leaves it alone.

- **A time inside a sentence** goes through one fragment that resolves the message with a marker in
  the time's place, splits it there and writes the text before, the `<time>` element, and the text
  after, each part escaped as usual. It works in any word order.
- **Kotlin** that wants a time on screen hands the instant to the template instead of formatting it.
- **The browser.** One static script, loaded by every page (the shell, the login page, the public
  form), rewrites each `time[datetime]` and `[data-ep-time-title]` written by `ep:time`, on load and
  on `htmx:load`, in the browser's zone (`Intl.DateTimeFormat`) and the page's language
  (`<html lang>`). It keeps the ISO patterns ADR 0057 kept, built from `formatToParts`; month names
  follow the language. The UTC instant moves to the element's `title`, so the exact value stays one
  hover away. The logs page's and the public form's own rewriting go.
- **Typed-in times.** A `datetime-local` or `date` input that stands for an instant keeps sending
  the browser's zone with the form, as `tz`, filled in by the same script: the logs and audit
  filters as now, and a key's expiry date is the start of that day in the reader's zone, not in UTC.
- **A guard.** The markup guards refuse `#temporals.format` on an instant in a template, and a
  `DateTimeFormatter` pattern formatting an instant in UI code, so a new time cannot skip the
  processor.

## Consequences

- One zone on every screen, and the one the reader lives in, from the first page on. The `'UTC'`
  arguments and the 19 `{0} UTC` messages go.
- The server holds no zone, sets no cookie, and renders the same HTML for every reader.
- Handler tests keep asserting UTC; browser tests pin Playwright's `timezoneId`, so a run does not
  depend on the machine's zone, and one test shows a shifted time.
- A time flashes from UTC to local as the page loads. Pages are small and the script runs as soon
  as the document is parsed, so it is brief.
- **A chosen zone later.** A person who wants a zone other than their browser's (an operator who
  wants UTC everywhere, someone working in another zone) is not served yet. When it is needed, it is
  a nullable `users.ui_time_zone` beside `users.ui_locale` (empty: follow the browser), written by
  the page as `<html data-ep-time-zone="…">` and preferred by the script. Nothing in this decision
  has to change for it.
- **Not changed.** These stay as they are, and say which zone they are in where they show one:
  - **Statistics buckets** are UTC days and months (`GetGenerationStatistics`); the page keeps
    saying "(UTC)".
  - **Documents** render dates in the render time zone (`Europe/Amsterdam` by default,
    [`docs/locale.md`](../locale.md)): a letter is dated where it is sent, not where it is read.
  - **REST, MCP and logs** carry instants with their offset, in ISO-8601.
  - **Emails and exports**, when they show a time, are read away from the browser and keep UTC with
    its label.

## Delivery

One pull request:

1. The `ep:time` processor, the sentence fragment and the script, with unit tests for the processor
   (instant, `OffsetDateTime`, `LocalDate`, each format) and for the script's formatting (zone,
   language, the ISO patterns, a tooltip, an HTMX swap).
2. The 106 template calls and the Kotlin-formatted times moved to the processor; the `UTC`
   arguments and messages dropped; the logs page's and the public form's own scripts replaced; the
   key expiry read in the reader's zone.
3. The guard, a pinned Playwright zone with one test of a shifted time, the docs
   ([`docs/ui-i18n.md`](../ui-i18n.md)) and a changelog fragment.
