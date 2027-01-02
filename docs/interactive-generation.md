# Interactive generation

> **Status:** Alpha, behind the `interactive-generation` feature toggle (off by default). Implements
> contract 2.1's interactive generation (contract ADR 0011). It may change in a minor release.

A caller asks for a document with the data it has. When data is missing, or every time if the
caller asks, the job waits for a person to complete the data in a form that Suite serves. The person
fills in the form, with a preview, and submits; the job then renders like any other.

The form is the only Suite page reachable without signing in. How it is secured is in
[`auth.md`](auth.md#the-interactive-generation-form-no-sign-in) and
[ADR 0055](adr/0055-interactive-generation-form-without-sign-in.md). Where a request keeps its form is [ADR 0056](adr/0056-where-an-interactive-request-keeps-its-form.md).

## The flow

1. **The caller** sends `generateDocument` with `interactive`:
   - `trigger`: `incomplete` (ask only when the data does not satisfy the contract) or `always`;
   - optionally `returnUrl`, `title`, `instructions`, `links`, `locale` and `expiresInMinutes`.

   With `incomplete` and valid data, the job renders straight away. Otherwise it waits in
   `awaiting-input`, and the response carries the form's link (`interactive.url`).

2. **The person** opens the link. The link works once and for minutes; the caller gets a fresh one
   from `getGenerationJobStatus` whenever it needs one. Only the caller that asked does: its
   application (any of its keys), or the same user without one. Anyone else who may read the job
   sees it waiting, without a link. Opening it starts a session on the form.
3. **The form** shows the fields the template's data contract asks for, pre-filled with what the
   caller sent, beside a preview of the document, which marks what is still missing. The server validates every preview and the
   submission; nothing in the browser is trusted.
4. **Submitting** moves the job to `pending`, and it renders. **Cancelling** cancels it
   (`cancelReason: user`). A form nobody completes in time is cancelled by a sweep every minute
   (`cancelReason: expired`).
5. **Back to the caller:** with a `returnUrl`, the browser goes there with `epistolaRequestId` and
   `epistolaRequestStatus` (`pending` or `cancelled`) added. Without one, the page says the document
   is on its way, or that it was cancelled. A form shown inside the caller's page tells that page
   instead (see [below](#inside-another-applications-page)).

The job's items and collect lines carry the `data` the document rendered with and `editedFields`,
the JSON Pointers of the fields the person changed. A job with a form gets a `cancelled` line on the
collect stream when it is cancelled.

The job binds its release when it is accepted, like every request: a release cut or deployed while
the form waits does not change what the job renders, nor the contract the form shows.

## The form

The fields are generated from the bound release's data contract (`FormDefinition.Generated`),
rendered for the person filling them in (`modules/editor/.../data-form/respondent-form.ts`):

- labels come from each property's `title`, or else the key in words (`invoiceNumber` becomes
  "Invoice number"); the `description` is the help text under the label;
- groups (objects) are always open, so what the caller sent is visible; lists have add and remove;
- inputs follow the type and format: email, date, number, a select or radio buttons for an `enum`,
  a checkbox for a boolean;
- an empty required field is marked only once the person has left it or tried to submit;
  a wrong value the caller sent is marked at once;
- on a wide screen the preview stays beside the fields and renders by itself, when the page opens and
  whenever the person pauses; on a phone it opens below the fields on request;
- while required data is missing, the preview marks each place in the document that needs it, as
  `dataHandling` with `missing: mark` does for a preview over the API
  ([generation](generation.md)), and the page says so. A wrong value is never rendered: the preview is
  refused until it is corrected, and the field is marked. With complete data the preview is exactly
  the document, apart from the watermark;
- only the preview is lenient. Data whose preview marks something missing, was refused for a wrong
  value, or could not be rendered cannot be submitted: the page stops it and says why. The server
  checks the data again on submit, whatever the page did, and a worker refuses anything incomplete or
  invalid. It does not render on submit, so a document that cannot be rendered is only stopped here
  when its preview was tried. A preview that could not be had (the server busy or unreachable, or the render out of time) says
  nothing about the data and stops nothing; one over the limit follows by itself;
- Submit and Preview work once the fields are there. Until then the page says it is loading, and only
  Cancel works;
- the actions stay at the bottom of the screen, with a count of the required fields left, and the
  form's expiry is shown in the reader's own time.

To make a good form, give the data contract's properties a `title` and a `description`.

The fields appear in the order the stored schema has them, which is not the order the contract was
written in (it is stored as PostgreSQL `jsonb`). A form designer will set the order, labels and
grouping; until then the form is generated.

## Inside another application's page

A form opens as a page of its own, unless the application that asks for it may show it in a frame on
its own pages. An administrator allows that per application, on its page under **Form embedding
addresses** (`applications.allowed_embed_origins`): the origins its pages are on, such as
`https://cases.example.org`. Without any, nothing may show its forms. It is about the forms only; the
signed-in UI follows `epistola.embedding.*` ([embedding](embedding.md)).

An application can ask before anybody needs a form: `ping` with its API key lists those origins in
`details.formEmbedOrigins`. Empty means that its address still has to be allowed here, or that this
installation is not reached over https; absent, that the server is too old to say. Its form then opens
as a page of its own.

The application puts a fresh link in an `<iframe>`, as it would send the browser there. 1024 pixels
or wider shows the preview beside the fields. The form then tells the page around it how it goes, with
`postMessage`:

```jsonc
{ "source": "epistola-form", "type": "opened", "requestId": "…" }
{ "source": "epistola-form", "type": "closed", "requestId": "…", "outcome": "submitted" }
```

- **`opened`**: the form is shown. It comes again when the page in the frame loads again, as after
  data the server refused, or when the application's own page does: the link in the frame is used by
  then, but the person's session still opens the form. An application that hears nothing within a few
  seconds should offer the form as a page of its own, with a fresh link: its address is not on the
  list, its own content security policy (`frame-src`) blocks the frame, or the link had expired.
- **`closed`**: the person is done with the form, and the frame can go. `outcome` is `submitted`,
  `cancelled`, `expired`, or `session-ended` when the person was away for too long: the form is still
  open then, and a fresh link opens it again. The form tells it when the person does something, so an
  application that wants to know of an expiry at once follows the job.

Check that a message's `origin` is this installation's. It says what the person did, not that the
document exists: ask `getGenerationJobStatus`, as after a return to `returnUrl`. The form does not go to
`returnUrl` in a frame, as that would load the application inside itself; only the closing page links to
it, for the whole window, in case nothing closes the frame.

Both addresses must be https: the application's on the list, and this installation's public base URL.
Without the second the list does nothing, and its forms open as a page of their own.

To develop an application against, `epistola.generation.interactive.allow-http-localhost` also lets
both be `http://localhost` or `http://127.0.0.1`, with any port. It is on in the `local` profile and
off everywhere else. Use the same of the two for the application and for an installation that runs
there too: between them a browser does not send the form's cookie.

With that setting on, the demo fills in the addresses of its "Demo application" by itself, for showing
its forms and for returning from them: `http://localhost` on port 4200, 8080 and 4180. Name others in
`epistola.demo.local-applications`. It leaves a list that is not empty alone. An address
always has its port: there is no way to allow every port.

When something fails on the server while the person submits or cancels, the frame says so and offers to
try again; the page around it is told nothing until the form has ended.

When the application is on the internet and this installation only on the organization's own network,
Chrome and Edge ask the person for permission to open something on the local network before they show
the frame ([Local Network Access](https://learn.microsoft.com/en-us/deployedge/ms-edge-local-network-access)).
An organization can allow an application beforehand with the browser policy
`LocalNetworkAccessAllowedForUrls`.

## Knowing whether a server has it

An authenticated `POST /api/ping` lists the features the server supports in `details.features`; a
version of Suite with this feature lists `interactive-generation`. That is about the version, not the
tenant: it is listed with the toggle off or without a public base URL, and then the request itself
answers 409 `interactive-generation-unavailable`. The list is in `EpistolaSystemApi`.

## From the web UI

A template's page has **Generate document** for whoever may generate documents in the tenant. The
dialog asks where to generate from (the catalog's latest release, or an environment, which renders
the release deployed there or the draft it follows), the variant, the data (starting from the
template's first data example) and, with the toggle on and a public base URL set, whether to ask for
the data in a form (no, when incomplete, always).

Each job then has a page of its own: its status, what it renders, the data, the fields changed in the
form, and the PDF to download. The form returns there. The page's link carries a token signed for the
person who started the job; see [`auth.md`](auth.md#following-a-generation-job-from-the-ui).

## Standard texts on the form

A field of type _rich text with placeholders_ is edited as rich text. With the `standard-texts`
feature (alpha) on, the form asks `POST /forms/{id}/text-options`, at the release or draft the
request was bound to, for what the field offers: the fields of the contract a placeholder may name,
to insert, and the standard texts written on the data type of one of its fields, in the form's
language, to choose from. A chosen text arrives with its placeholders put under that field, to edit
like anything typed. See [Standard texts](standard-texts.md).

Every value a placeholder names is a field of the contract, and the form shows every field of the
contract. So a placeholder never fills in a value the person filling in the form cannot see. Data
the caller sends beyond the contract stays in the data, but no placeholder can name it, and it is in
the page the person's browser receives.

## Trying it in the demo

The demo tenant has the toggle on, and the demo catalog's **Objection Decision** template is built
for it:

- from its page, **Generate document** with "Always" opens the form, pre-filled with the example, for
  a person to review and edit;
- through the REST API, send the example without `motivation` and `decisionDate`, with
  `trigger: incomplete`: the form asks for exactly those two.

The form needs `epistola.generation.interactive.public-base-url` set to the address the browser uses.
The `local` profile sets it to `http://localhost:4000`; elsewhere, without it, the dialog offers no
form, and a request's `interactive` cannot be honoured (see below).

## When no form can be served

Without a `public-base-url`, or with the tenant's `interactive-generation` toggle off, Suite cannot
serve a form. A request that asks for one is then:

- **refused** when a person would have to complete the data (`400`, a validation error on
  `interactive.trigger`): always with `trigger: always`, and with `trigger: incomplete` when the
  caller's data is incomplete. Rendering what the caller sent would skip the person it asked for;
- **rendered from the caller's data** with `trigger: incomplete` and complete data, as a server
  that predates interactive generation would: the response carries no `interactive`, which is how
  the caller tells.

Both are logged as a warning naming the reason.

## Settings

Under `epistola.generation.interactive`, which the Helm chart sets through `generation.interactive.*`.
The chart's `features.interactiveGeneration: true` switches the toggle on for every tenant, and is
refused without `generation.interactive.publicBaseUrl`:

| Setting                | Default | What it does                                                                                                                                                                                                                                                                                                                                                                                |
| ---------------------- | ------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `public-base-url`      | none    | The address people reach this installation at; links are built on it. **Required**: without it no form is served, whatever the toggle says.                                                                                                                                                                                                                                                 |
| `default-expiry`       | 24h     | How long a job waits for the person when the caller names no `expiresInMinutes`.                                                                                                                                                                                                                                                                                                            |
| `max-expiry`           | 7d      | The longest wait a caller may ask for; longer is refused. At most 30 days.                                                                                                                                                                                                                                                                                                                  |
| `link-lifetime`        | 15m     | How long a link can be opened. Between 1 minute and 1 hour.                                                                                                                                                                                                                                                                                                                                 |
| `session-idle-timeout` | 60m     | How long a person's session on the form lasts without a request; never past the job's wait.                                                                                                                                                                                                                                                                                                 |
| `allowed-origins`      | none    | Origins a caller **without** an application (a bearer token, the demo secret) may use as `returnUrl` or in `links`.                                                                                                                                                                                                                                                                         |
| `allow-http-localhost` | false   | Whether a form may be in a frame on `http://localhost` and `http://127.0.0.1` too, to develop against. On in the `local` profile.                                                                                                                                                                                                                                                           |
| `preview-concurrency`  | 4       | Previews this node renders at once, over all forms. Each form also gets one preview at a time and 20 a minute, and has its data checked at most 60 times a minute, which counts the previews refused for a wrong value too. Beyond that the form gets 429.                                                                                                                                  |
| `max-data-size`        | 1MB     | The most data the form takes back from the page, on a preview and on submit, on top of the size of what the caller filled in; more is refused with 413, and a submit shows the form again to shorten it. Between 64KB and 16MB. A submit is also bounded by the web server (`server.tomcat.max-http-form-post-size`, 2MB of encoded form): raise that when callers prefill forms with more. |

**Retention.** A waiting job lives in the partition of the month it was created in, so
`epistola.partitions.retention-months` must keep that partition for the longest wait. The boot is
refused when it would not.

**Personal data.** A form holds the caller's data and texts, and a result of a job with a form
carries the submitted data and edited fields. The form is dropped with its request: by retention,
and when the request is deleted with its tenant, template, variant, version or environment (a
trigger, ADR 0056). Results survive their tenant so collectors can still read them, but deleting the
tenant clears the data and edited fields they carry (`ForgetDeletedTenantResultData`); otherwise
results retention (`generation-results-retention-months`, 1 by default) removes them.

**Return addresses.** A `returnUrl` or link must start with an allowed address
(`ReturnUrlPolicy`):

- the calling application's own list, set on its page under **Form return addresses**
  (`applications.allowed_return_urls`, ADR 0054), such as `https://cases.example.org/zaken`;
- for a caller without an application (a person in the web UI, a bearer token, the demo secret),
  the installation's `allowed-origins`;
- always this installation's own origin, which the web UI's "Generate document" returns to.

"Starts with" is not a string prefix (`ReturnUrlPrefix`): the scheme, host and port must be the
entry's exactly, and the path, with dot segments resolved, must be the entry's path or lie under it
at a `/`. So `https://cases.example.org/zaken` allows `/zaken/Z-1` but not `/zakenlijst`,
`/zaken/../admin` or `https://cases.example.org.evil.example/zaken`; a path hiding a dot segment
or separator behind `%2e`, `%2f`, `%5c` or a backslash never matches. An entry of an origin alone
allows every page there. Anything else is refused with `url-not-allowed`.

**Rollback.** The migration that adds forms is not rollback-compatible: an installation that has
used the feature cannot go back to an earlier release.

## Where the code is

| Part                         | Where                                                                                                 |
| ---------------------------- | ----------------------------------------------------------------------------------------------------- |
| Accepting, waiting, expiring | `modules/epistola-core/.../documents/interactive/`, `GenerateDocument`, `ExpireInteractiveForms`      |
| Links, sessions, guard       | `InteractiveFormLinks` (one HMAC key per installation, a purpose per kind of token)                   |
| The public routes            | `apps/epistola/.../forms/InteractiveFormHandler.kt`, `InteractiveFormSecurityConfig`                  |
| The form in a frame          | `GetFormEmbedOrigins`, `GetEndedForm`, `static/js/pages/interactive-form-embed.js`                    |
| The form's fields            | `modules/editor/src/main/typescript/data-form/`, the `data-form` bundle                               |
| The page                     | `templates/forms/form.html`, `static/js/pages/interactive-form.js`, `static/css/interactive-form.css` |
| Generating from the UI       | `apps/epistola/.../handlers/TemplateGenerationHandler.kt`, `GenerationJobTokens`                      |
| What it costs the pipeline   | [Interactive generation load impact](interactive-generation-load-impact.md)                           |
