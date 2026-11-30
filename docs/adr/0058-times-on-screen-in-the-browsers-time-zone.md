# ADR 0058: Times on screen in the browser's time zone

- **Status:** Proposed (2026-11-30)
- **Date:** 2026-11-30
- **Deciders:** Epistola team
- **Tags:** ui, i18n, time
- **Related:** [ADR 0057](0057-localizing-the-user-interface.md) and
  [`docs/ui-i18n.md`](../ui-i18n.md) (the interface language, whose locale this formats with); [`docs/locale.md`](../locale.md) (the render time zone of a
  document, which this ADR leaves alone); [`docs/clock.md`](../clock.md)

## Context

The screens show a time in three different zones, depending on the page:

- **UTC, labelled.** 42 of the 106 `#temporals.format` calls in 43 templates pass `'UTC'`, and some
  messages say so (`ep.app.exchange.utc` is `{0} UTC`).
- **Unlabelled.** The other calls pass no zone. An `OffsetDateTime` prints in the offset it came
  with, an `Instant` in the server's zone; both are UTC in practice, but nothing says so.
- **The browser's.** The logs and audit pages send the browser's zone as a `?tz=` query parameter,
  read their `datetime-local` filters in it, and the logs page rewrites its times in the browser
  with `Intl.DateTimeFormat`. The public form rewrites its expiry time the same way.

A few times are formatted in Kotlin: the "last used" line of a live release
(`PublishLiveChoice`), the token claims on the profile page and the support sharing pause, each
with its own pattern. A key's expiry date is read as the start of that day in UTC.

Someone in Amsterdam who reads `2026-11-30 13:05` cannot tell whether that was an hour ago or now.
Every value behind these times is an instant (186 `OffsetDateTime` and 56 `Instant` timestamp
fields), so the zone it is shown in is a choice the screen makes, and it should make one choice.

**Decided:** every time on screen is shown in the time zone of the browser it is shown in. Not
the server's, not UTC, not a zone chosen per tenant or per person.

The question this ADR answers is how a server-rendered page learns that zone. The browser sends
its language with every request (`Accept-Language`), but no header carries its time zone: there is
no standard one and no shipped client hint. Only script running in the page knows it, through
`Intl.DateTimeFormat().resolvedOptions().timeZone`.

## Options

### A. Format in the browser

The server writes every time as `<time datetime="2026-11-30T12:05:00Z">` with UTC text, and one
static script rewrites each element in the browser's zone and the page's language, as the logs page
does now, again after every HTMX swap.

- No state anywhere: the zone is never sent, so it is never stale or missing.
- A time can only be rewritten when it is an element on its own. 23 of the calls sit inside a
  message ("Released on {0}"), so each such message is cut in two around markup. A time in an
  `<option>` label or a `title` tooltip cannot hold an element, and a line built in Kotlin returns
  text, not markup.
- The page shows UTC first and changes to local time once the script runs.
- A handler test only sees the UTC text; whether a time is right in Dutch, or in a zone, is a
  browser test.
- Typed-in times still need the zone sent with the form, as `?tz=` does now.

### B. Keep the zone in the session

The page's script posts the browser's zone once, the server keeps it in the session next to the
locale, and formats every time with it.

- It matches where the language is kept (ADR 0057).
- The post needs the CSRF token and a route, and is a write on every new session.
- The first page of a session, and every page after the session expires, is in UTC until the post
  lands, and a laptop that moves zones keeps the old one until the next session.
- The language belongs in the session because the person chooses it. Nobody chooses a time zone
  here: the browser reports it, and the session would only hold a copy.

### C. The browser keeps the zone in a cookie

One line of the shell's static script writes the browser's zone to a first-party cookie, `ep-tz`,
whenever it differs from what the cookie holds. Every request, a full page or an HTMX swap, carries
it, and the server formats every time in it, with the page's locale, as it does with the language.

- One helper replaces `#temporals.format`, so sentences, option labels, tooltips and text built in
  Kotlin keep working: they receive the time already in the right zone.
- A typed-in time is read in the same zone, so the logs and audit `?tz=` parameters go away.
- A moved laptop shows the new zone from its next request.
- The cookie holds no identifier and changes nothing on the server, so it needs no CSRF token and
  works on any node of a cluster without the session.
- The first page a browser ever loads from the suite, before the script ran, has no zone. It shows
  UTC and says so, so it is never wrong, only less convenient.

## Decision

**C.** The browser writes its zone to the `ep-tz` cookie, and the server shows every time in that
zone.

- **Writing it.** A static script loaded by every page — the shell, the login page, the public form
  — writes `ep-tz=<IANA zone>; Path=/; SameSite=Lax; Max-Age=<one year>; Secure` (`Secure` when the
  page is served over HTTPS) whenever the cookie is missing or differs. It is not `HttpOnly`: the
  script writes it, and it holds nothing a script may not read.
- **Reading it.** A `UiZoneResolver`, next to the `LocaleResolver`, reads the cookie on each
  request and accepts a value only when `ZoneId.of` parses it as a region (`Europe/Amsterdam`), not
  an offset or garbage. Anything else is no zone.
- **No zone means UTC, labelled.** Without a usable cookie a time is shown in UTC with `UTC` after
  it. With one, a time carries no zone label: it is the reader's own.
- **One helper formats.** Templates format a time with `#times.format(value, pattern)`, which
  takes the zone from the resolver and the locale from the page. A `LocalDate` is a day, not an
  instant, and is formatted without a zone. Kotlin that puts a time into text passes the instant
  as a `UiText` argument; it is formatted at the edge, where the locale already is. Patterns stay
  the ISO ones ADR 0057 kept (`yyyy-MM-dd HH:mm`); month names follow the language.
- **Typed-in times.** A `datetime-local` or `date` input that stands for an instant is read in the
  same zone: the logs and audit filters lose their `?tz=` parameter, and a key's expiry date is the
  start of that day in the reader's zone, not in UTC.
- **A guard.** The markup guards refuse `#temporals.format` in a template, and the i18n guard
  refuses a `DateTimeFormatter` pattern formatting an instant in UI code, so a new time cannot
  bypass the zone.

## Consequences

- One zone on every screen, and the one the reader lives in. The `'UTC'` arguments, the "UTC"
  suffixes of messages and the two `?tz=` parameters go; the logs page's and the public form's own
  rewriting script go with them.
- The suite sets a second cookie next to the session. It is functional and first-party, holds no
  identifier and no personal data beyond a time zone, and is documented with the session cookie.
- Pages that hold a time depend on a cookie, so a shared cache must not serve one reader's page to
  another. UI pages are not cacheable today; if one becomes so, it varies on the cookie.
- **Not changed.** These stay as they are, and say which zone they are in where they show one:
  - **Statistics buckets** are UTC days and months (`GetGenerationStatistics`). Shifting them to
    the reader's zone means bucketing per zone in the database; the page keeps saying "(UTC)".
  - **Documents** render dates in the render time zone (`Europe/Amsterdam` by default,
    [`docs/locale.md`](../locale.md)): a letter is dated where it is sent, not where it is read.
  - **REST, MCP and logs** carry instants with their offset, in ISO-8601.
  - **Emails and exports**, when they show a time, are read away from the browser and keep UTC
    with its label.
- **Tests.** Handler tests send an `ep-tz` cookie and assert the shifted time, and one asserts the
  labelled UTC without it. Browser tests pin Playwright's `timezoneId`, so a run does not depend on
  the machine's zone.
- **Not decided here.** A person choosing a zone other than their browser's (a profile setting
  that would take precedence over the cookie) is left out until someone asks for it; the resolver
  is the one place it would go.

## Delivery

One pull request, after ADR 0057's pages are merged, since it touches the same templates:

1. The cookie script, `UiZoneResolver` and `#times`, with unit tests for the resolver (region,
   offset, garbage, missing) and the helper (zone, locale, `LocalDate`).
2. All 106 template calls and the Kotlin-formatted times moved to the helper; the `UTC`
   arguments and suffixes dropped; the logs and audit filters and the key expiry read in the zone.
3. The guards, the handler tests with and without the cookie, a pinned Playwright zone, the docs
   (`docs/ui-i18n.md`, the cookie in `docs/auth.md`) and a changelog fragment.
