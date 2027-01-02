# ADR 0055: The interactive generation form, a page without sign-in

- **Status:** Accepted — implemented (alpha, behind the `interactive-generation` toggle)
- **Date:** 2026-11-20
- **Deciders:** Epistola team
- **Tags:** security, authentication, generation, forms
- **Related:** contract ADR 0011 (interactive generation), epistola-contract#134 (short-lived
  links), [ADR 0010](0010-strict-script-src-csp.md) (strict CSP), [ADR 0054](0054-applications-credentials-and-grants.md)
  (applications), [`docs/interactive-generation.md`](../interactive-generation.md),
  [`docs/auth.md`](../auth.md#the-interactive-generation-form-no-sign-in)

## Context

Contract 2.1 lets a caller ask that a person complete a document's data in a form before it renders.
That person has no Epistola account: the caller (a case system, a portal) authenticated them and
hands them a link. So Suite serves, for the first time, a page reachable without signing in — and
behind it a preview, which runs the renderer.

This is the surface to review hardest. Three questions decide its shape:

1. What does the link prove, for how long, and what happens when it leaks (browser history, a
   forwarded email, a screenshot, a `Referer`)?
2. What keeps a post to the form from being forged by another site, without Spring's session-bound
   CSRF token?
3. What keeps the preview from being a free, anonymous renderer?

A fourth arose when the web UI started jobs with a form: a signed-in person returning from the form
must see their own job, while `DOCUMENT_VIEW` reads every document in the tenant. The same holds for
the job status over REST, which hands out links (§8).

## Decision

### 1. Links are short-lived, single-use codes; the form runs on a session

- **The link** is `/forms/{requestId}?authCode={code}`. The code is signed (HMAC-SHA256) by the
  installation over the request, its own expiry (`link-lifetime`, 15 minutes by default) and a
  nonce. Nothing is stored when one is handed out, so `getGenerationJobStatus` hands out a fresh one
  on every call; a caller fetches one when the person is about to open it.
- **Opening it redeems it once:** the nonce is recorded (`generation_form_link_redemptions`), and a
  second opening finds it used. The response sets a session cookie and redirects to the URL without
  the code, so the code never stays in the address bar or the history.
- **The session** is a signed token in an `HttpOnly`, `SameSite=Lax` cookie scoped to
  `/forms/{requestId}` (`Secure` behind an https public base URL). Its expiry slides with use
  (`session-idle-timeout`) and never passes the job's own wait.

A leaked link is therefore dead within minutes, and after the person has opened it, at once.

### 2. A guard in the page instead of Spring's CSRF token

The form's chain (`InteractiveFormSecurityConfig`) is stateless: no HTTP session, no login
redirect, no Spring CSRF. Every post (submit, cancel, preview) carries a guard signed over the
request, written only into the form's own page. Another site can make the browser send the
`SameSite=Lax` cookie only on a top-level GET, and cannot read the page to learn the guard.

### 3. One key, a purpose per kind of token

One random key per installation, stored in `app_metadata` and held by `InstallationSigner`, signs every kind of token: link codes,
sessions, guards, and the UI's job tokens (below). Each kind has its own purpose label inside the
MAC, so none passes for another. Deleting the key rotates all of them at once. Nothing is stored per
token except the redeemed nonces.

### 4. Nothing reaches a form by its id alone, and failures look alike

The core commands (`GetInteractiveForm`, `SubmitInteractiveForm`, `CancelInteractiveForm`,
`PreviewInteractiveForm`) check the session themselves; they are `SystemInternal` because the person
has no principal, and the session is the authority over one form and nothing else. An unknown
request, a request without a form, a forged, expired or used code, and a closed form all get one
neutral page, so the page does not reveal which forms exist. Responses send
`Referrer-Policy: no-referrer`, `Cache-Control: no-store` and the UI's strict CSP, with
`form-action 'self'` plus the origin of the form's return address, where submitting redirects (a
browser holds that redirect to `form-action` too).

### 5. The preview renders only the job's own target, within bounds

The preview's body is data only: the job's bound release or draft, variant and theme are fixed when
the job is accepted. A wrong value is not rendered (the answer lists which). Missing data is, since
December 2026: each place that needs it is marked (contract ADR 0013), so the preview cannot be taken for
the document, and data that is complete still previews as exactly what submitting produces.
Each form gets one preview at a time and 20 a minute; each node renders `preview-concurrency` (4)
at once over all forms, on the request thread, outside the job queue. Beyond that: 429.

### 6. Where the person returns is the caller's, within allowed addresses

A `returnUrl` or link must start with an allowed address: one of the calling application's own
(ADR 0054, set on its page), or for a caller without an application one of the installation's
`allowed-origins`, or this installation's own origin. "Starts with" means the same scheme, host and
port, and a path under the entry's at a `/` after resolving dot segments (`ReturnUrlPrefix`); never
a string prefix, which a look-alike host (`cases.example.org.evil.example`), a sibling path or a
`..` would get past, and never a path that hides a dot segment behind percent-encoding.

### 7. The UI follows its own jobs by a token, never a bare id

When the web UI starts a job (with or without a form), it follows it at
`…/templates/{key}/jobs/{token}`. The token is signed with the same key under its own purpose, over
the request, the signed-in person's user id and an expiry. Every job route answers 404 unless the
token is valid, unexpired, names the signed-in person and names a job of that tenant and template.
The form's return URL carries it, so it shows up in history; to anyone else it is useless.

### 8. Only the caller that asked gets a link from the job status

A link controls the form: whoever opens it submits the data the document renders from, or cancels.
`DOCUMENT_VIEW` reads every job of the tenant for a person, a bearer token and an application that
sees every document, so handing a link to every reader of a job would let a reader write into
another application's flow. The request records who asked (`requested_by`: the caller's
application, so any of its keys, or its user id without one), and the job status hands a link only
to that caller. Every other reader sees the job wait, without one.

### 9. A form in a frame: per application, and only there a looser cookie

_Added 2027-01-01 (#1746)._ An application may want to show the form inside its own page. Until then a
form followed the installation's embedding setting (ADR 0015), which is for the demo, opens the whole
signed-in UI, and did not work on another site: a browser does not send a `Lax` cookie there.

- **Who may** is a list of origins per application (`applications.allowed_embed_origins`), empty by
  default. It becomes the form's `frame-ancestors`, read at every request, so taking an address off
  works at once. `X-Frame-Options: DENY` stays on every other answer.
- **The cookie** is `SameSite=None; Secure; Partitioned` only when the browser says the form is opened in
  a frame (`Sec-Fetch-Dest`) and the application has such a list. Everywhere else it stays `Lax`.
- **Against forged posts** §2 then loses its first line. What is left: the guard, `frame-ancestors`, a
  partition for each site around the form, and a check added for every form, in a frame or not: a post of
  which the browser says that another site or host made it (`Sec-Fetch-Site`) is refused.
- **Https only**, for the addresses on the list and for this installation. Whoever is on the network
  can put any page on an http address. Excepted is `http://localhost`, where an installation allows
  it (`allow-http-localhost`, in the `local` profile), to develop against. Over http a browser also
  does not say that a page is in a frame, or send the form's cookie to one on another site.
- **A used link** opens the form again for who has a live session on it. The page around the form holds
  the link, and asks for it again when it loads again.
- **The end** is told to the page around it with `postMessage`, to the allowed origins only, and carries
  the request id and the outcome, no data. It is a hint; the job's status stays the truth.
- **Failures still look alike** (§4). Only who holds a session, or the guard of a page they had open,
  gets an answer that an allowed page may show. That answer says how the form ended, if it did: a
  session never outlasts the form, so nobody would hear of an expiry otherwise. Any other answer is
  the neutral page, which nobody may frame. An application notices that it hears nothing, and offers
  the form as a page of its own.

## Alternatives considered

- **For a frame: the session in the page instead of a cookie.** Works wherever cookies do not, but
  scripts on the page could read it, and loading the frame again would lose it.
- **For a frame: the return addresses as the list.** One list less to fill in, but an application that
  only wants people back would let its pages frame the form without asking for it.
- **Long-lived links, or the request id as the secret.** Simple, and the contract allowed it at first,
  but a link in an email or a history outlives its purpose. Rejected for short-lived single-use
  codes (epistola-contract#134).
- **Tokens stored in the database**, looked up per request. Revocable one by one, but every link
  handed out writes a row, and the status call hands one out each time. Signed tokens store nothing;
  only redemptions are recorded, to make links single-use.
- **JWTs.** The same idea with a larger format and algorithm choices to get wrong. An HMAC over a
  fixed binary payload is all that is needed.
- **Spring Security's session and CSRF token on the public chain.** Would create an HTTP session per
  anonymous visitor and tie the form to the UI's session store. The guard does the job without it.
- **Rendering incomplete data in the preview leniently.** Kinder to the person, but then the preview
  is not what submitting produces. Deferred at first, then adopted for missing data only, once a render
  could mark the gaps; a wrong value is still refused, since the person can correct it on the spot.

## Consequences

- Suite has an anonymous surface. It stays alpha until a security review of the chain, the tokens
  and the preview bounds.
- Rotating the key (deleting it) invalidates every open link, session and UI job token together;
  there is no revoking one token on its own, but closing a form (submit, cancel, expiry) makes its
  session useless.
- Every opened link adds a redeemed nonce; the expiry sweep deletes it once the link would have
  expired anyway, so the table holds at most `link-lifetime` worth of openings.
- The editor's static bundles (`/editor/**`) are reachable without signing in, because the form loads
  one. They are code, not data.
- A new kind of token signed with the installation key must take a purpose of its own, and a test that
  the other kinds do not pass for it.
