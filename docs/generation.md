# Document Generation Architecture

This document describes the architecture for document generation (PDF/HTML) in Epistola Suite.

## Overview

Epistola Suite uses **server-side rendering in Kotlin** for all document generation. All rendering happens on the backend with no client-side JavaScript required for output.

## Rendering Paths

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                        Rendering Architecture                                │
│                                                                              │
│  ┌──────────────────┐                                                        │
│  │ Template Model   │                                                        │
│  │ + Input Data     │                                                        │
│  └────────┬─────────┘                                                        │
│           │                                                                  │
│           ├──────────────────────────────────────────┐                       │
│           │                                          │                       │
│           ▼                                          ▼                       │
│  ┌─────────────────────┐                   ┌─────────────────────┐           │
│  │ HtmlRenderer        │                   │ DirectPdfRenderer   │           │
│  │ (Kotlin)            │                   │ (iText Core)        │           │
│  └──────────┬──────────┘                   └──────────┬──────────┘           │
│             │                                         │                      │
│             ▼                                         │                      │
│  ┌─────────────────────┐                              │                      │
│  │ HTML Output         │                              │                      │
│  └──────────┬──────────┘                              │                      │
│             │                                         │                      │
│       ┌─────┴─────┐                                   │                      │
│       │           │                                   │                      │
│       ▼           ▼                                   ▼                      │
│  ┌─────────┐ ┌──────────────┐              ┌─────────────────────┐           │
│  │ iText   │ │ Playwright   │              │ PDF Output          │           │
│  │ pdfHTML │ │ (Chromium)   │              │ (direct, fastest)   │           │
│  └────┬────┘ └──────┬───────┘              └─────────────────────┘           │
│       │             │                                                        │
│       ▼             ▼                                                        │
│  ┌─────────────────────┐                                                     │
│  │ PDF Output          │                                                     │
│  │ (from HTML)         │                                                     │
│  └─────────────────────┘                                                     │
└─────────────────────────────────────────────────────────────────────────────┘
```

## Output Formats

| Format             | Renderer                       | Use Case                          |
| ------------------ | ------------------------------ | --------------------------------- |
| **HTML**           | HtmlRenderer                   | Web display, email, preview       |
| **PDF (direct)**   | DirectPdfRenderer + iText Core | Fast PDF, simple layouts          |
| **PDF (via HTML)** | HtmlRenderer + iText pdfHTML   | Good CSS support, pure JVM        |
| **PDF (via HTML)** | HtmlRenderer + Playwright      | Best CSS fidelity, needs Chromium |

## Key Decisions

| Decision            | Choice               | Rationale                                 |
| ------------------- | -------------------- | ----------------------------------------- |
| Rendering location  | Server-side (Kotlin) | Single source of truth, security, control |
| Primary PDF engine  | iText Core (direct)  | Fast, pure JVM, no external dependencies  |
| Fallback PDF engine | Playwright           | Complex CSS layouts when needed           |
| Editor preview      | WebSocket to server  | Real-time preview with server rendering   |
| MVP approach        | Synchronous          | Simple first, async later                 |

## Requesting a document

An application asks an environment for a document and gets it from the release deployed there
(`POST /api/tenants/{tenantKey}/documents/generate`, or `/documents/preview` for a PDF straight back,
media type `application/vnd.epistola.v2+json`):

```http
POST /api/tenants/acme-corp/documents/generate
Content-Type: application/vnd.epistola.v2+json

{
  "registry": "local",
  "namespace": "acme",
  "catalogKey": "letters",
  "templateKey": "invoice",
  "variantKey": "default",
  "environmentKey": "production",
  "data": { "customer": { "name": "John Doe" } }
}
```

The catalog is named in full: `registry`, `namespace` and `catalogKey`. **Name the registry.** Omitted
or null, it is the installation's default registry (contract `GenerateDocumentRequest`), which is where
the catalogs Epistola ships and those installed from the Exchange live, not a tenant's own: those are
on `local`. A request for a tenant's own catalog without `registry: "local"` is answered 404
`not-found` with `missing.kind = catalog`. The catalog page and a template's API tab show the values
to send. `versionRange` picks among the releases deployed to the environment; without it, the highest.

### The caller's context

A request (or each item of a batch) may carry `context`: data of the caller's own, which Epistola
stores with the job and returns unchanged on the result line from collect, whatever its status, and on
the job's item. A caller that keeps no state, such as a notification handler, can then act on the
result without fetching what it needs again (contract 2.2, epistola-suite#1590):

```json
"context": { "caseId": "ZAAK-2026-0042", "notifyReference": "6f1c2a90" }
```

It is a flat object of up to 25 strings of at most 255 characters, under keys of 1 to 64 letters,
digits, `_`, `.` or `-`, and at most 3072 bytes of UTF-8 for keys and values together
(`CallerContexts`). A context over a limit is refused with 400 `validation-error`, naming the field (in
a batch, `items[i].context`) and the limit: `max-items`, `pattern`, `max-length`, or
`context-too-large` for the bytes. A value with a NUL character, which cannot be stored, is refused as
`pattern`. Nothing is cut off.

Epistola does not read it: it never reaches a template or the PDF's [generation context](#generation-context),
and it is not logged, traced or indexed. It is stored on the request and copied onto the result
(`context` on `document_generation_requests` and `generation_results`), and goes when their partitions
are dropped; a deleted tenant's results lose it with their form data. A result emitted by a node of
2.2.2 or earlier during a rolling upgrade lacks the copy (SQL `NULL`; a request without a context
leaves JSON `null`), and collect reads it from the request. It is meant for references (ids, keys,
codes), not personal data. The web UI and MCP do not take one: a person starting a document has
no state to carry.

### Asking a person for the data first (alpha)

With `interactive` in the request and the `interactive-generation` toggle on, a job whose data does
not satisfy the contract (or every job, with `trigger: always`) waits in `awaiting-input` instead of
going to the queue, and the response carries a link to a form Suite serves. A waiting job is not in
flight: queue and in-flight metrics leave it out. Once the person submits, it moves to `pending` and
renders like any other; a form not completed in time is cancelled with `cancelReason: expired`. See
[Interactive generation](interactive-generation.md).

A template's page in the web UI starts the same request: **Generate document**, optionally with a
form, followed on a page of its own until the PDF can be downloaded.

### Marking missing, invalid and used data in a preview (alpha)

A preview is refused when its data breaks the data contract, and does not show which text comes from
the data. `dataHandling` on `/documents/preview` changes either, per kind (contract ADR 0013):

```json
"dataHandling": { "missing": "mark", "invalid": "mark", "used": "mark" }
```

| Member    | Default  | With `mark`                                                                                                                       |
| --------- | -------- | --------------------------------------------------------------------------------------------------------------------------------- |
| `missing` | `refuse` | Renders although required data is missing, with a marking at each place that needs it                                             |
| `invalid` | `refuse` | Renders although supplied data is wrong, showing the value as supplied, as plain text, marked                                     |
| `used`    | `plain`  | Highlights where data is used: shown in the document, or only deciding what it shows (a condition, the list a table repeats over) |

A legend at the foot of each page that has markings explains them; they differ in line and label as
well as in color. It works for a release, a draft and through an environment. Without `dataHandling`
a preview is exactly as before.

- **Missing or invalid** is decided by `TemplateDataFaults`. A null or an empty text the contract
  refuses counts as missing, and so do too few items in a list; other violations are invalid. A
  choice (`oneOf`, `anyOf`) is judged by the option the data comes closest to. This is not the
  split of [the data analysis](data-contracts.md), which lists fields to ask someone for.
- **The kind left at `refuse`** still answers 400 `template-data-invalid`, naming only what has to be
  solved.
- **With `missing: mark`, empty data is taken as given.** Otherwise a preview of a release without
  data uses the first data example.
- **Values computed from missing data** are replaced by the marking, never by a partial result. The
  renderer follows data through each expression (`DataTracer`); where it cannot tell whether a
  condition can be decided, it treats it as undecided and shows the content, marked.
- **Generation never does this.** `GenerationService` refuses a marking for anything but a preview.

Whether a server supports this is in `details.features` of `POST /api/ping`, as
`preview-data-handling`. The editor preview and the MCP tools do not offer it.

## Rendering a document

### Components

```
┌─────────────────────────────────────────────────────────────────────┐
│                         Spring Boot                                  │
│                                                                      │
│  ┌────────────────────┐                                              │
│  │ UI, REST, MCP or   │                                              │
│  │ render worker      │                                              │
│  └─────────┬──────────┘                                              │
│            │                                                         │
│            ▼                                                         │
│  ┌────────────────────┐    ┌─────────────────────────────────────┐  │
│  │ GenerationService  │───►│ Release content + resolved theme    │  │
│  └─────────┬──────────┘    └─────────────────────────────────────┘  │
│            │                                                         │
│            ▼                                                         │
│  ┌────────────────────┐    ┌─────────────────────────────────────┐  │
│  │ ExpressionEvaluator│───►│ Evaluate {{expressions}} in blocks  │  │
│  └─────────┬──────────┘    └─────────────────────────────────────┘  │
│            │                                                         │
│            ▼                                                         │
│  ┌────────────────────┐    ┌─────────────────────────────────────┐  │
│  │ DirectPdfRenderer  │───►│ Convert blocks to iText elements    │  │
│  │ (iText Core)       │    │ - TextBlock → Paragraph             │  │
│  └─────────┬──────────┘    │ - TableBlock → Table                │  │
│            │               │ - ColumnsBlock → MultiColumn         │  │
│            ▼               │ - etc.                               │  │
│  ┌────────────────────┐    └─────────────────────────────────────┘  │
│  │ PDF bytes          │                                              │
│  └────────────────────┘                                              │
└─────────────────────────────────────────────────────────────────────┘
```

### Block Rendering (iText)

| Block Type    | iText Element                           |
| ------------- | --------------------------------------- |
| `text`        | `Paragraph` with styled `Text` elements |
| `container`   | `Div`                                   |
| `columns`     | `Table` with column layout              |
| `table`       | `Table` with cells                      |
| `conditional` | Render matching branch or nothing       |
| `loop`        | Repeat child elements for each item     |

### SVG images

An SVG image asset is converted by iText's SVG module, always through `SafeSvgConversion`
(`modules/generation`); a guard (`SvgConversionUsageTest`) keeps `SvgConverter` out of any other
production file. An SVG renders from its own bytes only: the resource retriever refuses every URL,
so `<image href>`, `<link rel="stylesheet">`, `xml-stylesheet` and `@font-face` sources are never
fetched or read from disk, and `@import` rules are removed before iText's CSS parser sees them.
Inline base64 `data:` images, `#fragment` references, shapes and text keep working; text uses the
standard PDF fonts, as before. An SVG that referenced something external renders without it.

Uploads are checked as well (`SvgContentPolicy` in `modules/epistola-core`): every write path —
the web UI, REST, MCP and catalog import — refuses an SVG with a DOCTYPE, scripts, event-handler
attributes, external `href`s, or CSS that imports or points at anything but a fragment or a
`data:` URI. SVGs stored before that check are covered by the render-time rules above.

### Image size budget

Embedding an image decodes it to its full pixel size, so a small file that declares a huge size (a
"decompression bomb") would take a render node's memory. `ImageDecodeBudget` (`modules/generation`)
reads the size from the header only, with ImageIO, and allows at most 40 million pixels. A raster
image whose size ImageIO cannot read is refused rather than trusted, because iText decodes files
ImageIO rejects. An SVG is measured by the images it embeds as `data:` URIs in an `href` or a CSS
`url()`, whatever type they declare; a nested SVG `data:` URI or one not in base64 is refused. The
check runs when an image is received (`ImagePixelPolicy` on upload and import) and again right before
the renderer decodes one, so images stored before it are covered; a refused image fails a strict
render and shows a placeholder in a preview (EPIS-2026-008).

### Render budget

A render has a budget as a whole, besides the per-expression bounds below (`RenderLimits`,
EPIS-2026-009). Layout time grows quadratically with the number of elements — 10,000 paragraphs take
about 3 seconds, 20,000 about 10, 80,000 about 200 — and a template that loops over request data lets the caller
choose that number. So a render stops with `RenderLimitExceededException` once one pass has rendered
more than `max-elements` nodes and loop iterations together, or once it has run past its timeout,
checked between nodes and between laid-out top-level elements. The UI preview answers `422` with
the reason, and refuses a request body over 8 MB with `413`; a generation job fails with the reason.

| Property                                               | Default | Effect                                                                                         |
| ------------------------------------------------------ | ------- | ---------------------------------------------------------------------------------------------- |
| `epistola.generation.render-limits.max-elements`       | `20000` | Nodes plus loop iterations per rendering pass                                                  |
| `epistola.generation.render-limits.generation-timeout` | `15s`   | How long a generated document may render                                                       |
| `epistola.generation.render-limits.preview-timeout`    | `5s`    | How long a preview may render, except on an interactive form, which has the generation timeout |

The Helm chart sets them through `generation.renderLimits.*`.

### Expression Evaluation

Epistola evaluates two expression languages, with the language stored per expression in the
`Expression` model (`{"raw": "...", "language": "jsonata"}`): **JSONata**, the default and the only
one the editor writes, and **simple path**, a plain dot-path lookup.

The model, generated from `epistola-contract`, also lists `javascript`. **JavaScript expressions are
no longer supported** (see [JavaScript expressions](#javascript-expressions-removed) below).

#### JSONata (Recommended)

Concise syntax purpose-built for JSON data transformation:

```jsonata
customer.name                           // Property access
items[active]                           // Filter: items where active is true
items.price                             // Map: extract price from each item
$sum(items.price)                       // Aggregation
first & " " & last                      // String concatenation
$formatNumber(price, "#,##0.00")        // Number formatting
active ? "Yes" : "No"                   // Conditional
```

Implementation: [Dashjoin JSONata](https://github.com/dashjoin/jsonata-java) (Java)

#### What one expression may cost

A template's expressions run inside the suite — the editor preview renders whatever model its author
sends — so one expression is bounded (`JsonataEvaluator`):

- **5 seconds** and **100 levels of recursion**, checked between evaluation steps;
- **`$pad` to at most 100 characters**: the built-in is shadowed by one that refuses a wider width,
  because a single call runs to completion inside one step;
- an expression **nested too deeply** to parse or evaluate is refused rather than overflowing the stack.

An expression past a limit fails the render with `ExpressionLimitException`, naming the expression:
the editor preview shows the message, and a document's generation fails with it. Every other
expression error (an unknown function, a type mismatch) still renders as empty.

#### JavaScript expressions (removed)

Earlier releases also evaluated `language: "javascript"` with GraalJS. The editor never offered it,
and the engine could not bound an expression's running time or memory, so one expression could
occupy a shared render worker indefinitely. It has been removed, together with the GraalVM
polyglot dependencies. A JavaScript expression is never evaluated as another language:

- **On write** — saving in the editor, the REST API, catalog and ZIP import, and the MCP
  authoring tools all run the template validator, which rejects a template or stencil containing
  one with `TEMPLATE_EXPRESSION_INVALID` ("JavaScript expressions are no longer supported. Rewrite
  the expression in JSONata.").
- **On render** — a template stored by an earlier release still loads and can be opened and fixed
  in the editor, but previewing or generating it fails with the same message.

Nothing is migrated or deleted. To find working models that still contain one in each catalog's
next version, run this against the suite database (PostgreSQL), then rewrite each expression in
JSONata, mark the template ready and release its catalog:

```sql
-- Template variants
SELECT t.tenant_key, c.catalog_key, t.id AS template, v.id AS variant
FROM version_template_variants v
JOIN version_templates t
  ON t.tenant_key = v.tenant_key AND t.version_id = v.version_id AND t.resource_id = v.template_resource_id
JOIN catalogs c
  ON c.tenant_key = t.tenant_key AND c.catalog_id = t.catalog_id AND c.next_version_id = t.version_id
WHERE jsonb_path_exists(v.template_model, '$.** ? (@.language like_regex "^\\s*javascript\\s*$" flag "i")')
ORDER BY 1, 2, 3, 4;

-- Stencils
SELECT s.tenant_key, c.catalog_key, s.id AS stencil
FROM version_stencils s
JOIN catalogs c
  ON c.tenant_key = s.tenant_key AND c.catalog_id = s.catalog_id AND c.next_version_id = s.version_id
WHERE jsonb_path_exists(s.content, '$.** ? (@.language like_regex "^\\s*javascript\\s*$" flag "i")')
ORDER BY 1, 2, 3;
```

Releases keep the content they were cut with; a release cut before the rewrite still holds the
JavaScript expression and fails to render until a new release replaces it.

The template query is exercised by `JavaScriptExpressionRejectionIntegrationTest`; keep the two in
step.

#### System Parameters

System parameters are runtime values provided by the rendering engine:

| Parameter           | Type                  | Description                                                          |
| ------------------- | --------------------- | -------------------------------------------------------------------- |
| `sys.render.time`   | string (ISO-8601 UTC) | Render timestamp. Use `$formatDate()` for locale-specific formatting |
| `sys.pages.current` | integer               | Current page number (available in headers/footers only)              |
| `sys.pages.total`   | integer               | Total number of pages in the document                                |

Example:

```jsonata
$formatDate(sys.render.time, "dd-MM-yyyy")       // "03-04-2026"
$formatDate(sys.render.time, "dd-MM-yyyy HH:mm") // "03-04-2026 10:30"
```

#### Evaluator Architecture

```
┌─────────────────────────────────────────────────────────┐
│ CompositeExpressionEvaluator                            │
│                                                         │
│   expression.language                                   │
│           │                                             │
│     ┌─────┴───────┬──────────────────┐                  │
│     ▼             ▼                  ▼                  │
│ ┌─────────┐ ┌────────────┐ ┌─────────────────────────┐  │
│ │ Jsonata │ │ SimplePath │ │ javascript: rejected    │  │
│ │Evaluator│ │ Evaluator  │ │ (UnsupportedExpression- │  │
│ │         │ │            │ │  LanguageException)     │  │
│ └─────────┘ └────────────┘ └─────────────────────────┘  │
└─────────────────────────────────────────────────────────┘
```

### Page headers and footers

A template may contain any number of `pageheader` and `pagefooter` nodes, anywhere a block can go:
inside stencils, conditionals, loops and containers, but never inside another header or footer.
Where one sits decides which pages it applies to. The design and the alternatives weighed are in
[ADR 0027](adr/0027-page-headers-and-footers-by-section.md).

#### Terms

```
┌──────────────────────────────┐
│ top band      ← page header  │  reserved when the page is created
├──────────────────────────────┤
│                              │
│ body: the flow of blocks     │  laid out top to bottom, page by page
│                              │
├──────────────────────────────┤
│ bottom band   ← page footer  │  reserved when the page is created
└──────────────────────────────┘
```

- **Band**: the strip at the top or bottom of a page, between the page margin and the body, that
  a page header or footer is drawn into. Its height is the header's or footer's own height
  (`max(height prop, measured content)`, see auto-grow below). A page without a header or footer
  has no band there, only the page margin. In the code, "page band" means a header or a footer.
- **Flow**: the template's blocks in document order, as they render, after conditionals are
  evaluated and loops are repeated. A header or footer is a block in the flow like any other; it
  draws nothing there, but its position decides which pages it applies to.
- **Section**: the part of the flow between two page breaks. Each section starts on a new page.
- **Landing page**: the page on which a header's or footer's position in the flow ends up. It is
  known only once layout has placed the content around it.
- **Occurrence**: one rendered header or footer. A header inside a loop renders once per
  iteration, each with its own data, so one node can have many occurrences.
- **First-page variant**: two headers in a row at the start of a section; the first covers the
  section's first page, the second the pages after it.
- **Positional model**: the rules before this change (at most two headers, both at the top of the
  document; one footer on every page). Releases cut against earlier rendering defaults still render
  that way.

**Page breaks divide the rendered flow into sections.** A page break inside a false conditional
does not divide it, and one inside a loop divides it once per iteration. A block is _at the start
of its section_ when nothing that draws content comes before it in the section; containers,
stencils, conditionals, loops and other headers or footers do not count as content.

Headers apply to what comes after them:

- At the start of a section (the document start, or right after a page break) a header applies
  from that page. Several there in a row form a first-page variant: the first applies to the
  section's first page, the next to its second page, and the last continues from there.
- After content, a header takes over from the page after the one it lands on. Several landing on
  one page take over one page at a time, in flow order.
- A header lasts until the next one takes over. Pages before the first header have none.

Footers apply from the page they land on:

- The first footer that lands on a page is that page's footer, and it carries on to the pages
  after it until another footer lands. A later footer landing on a page that already has one is
  skipped.
- Pages before the first footer lands take the first footer, so a single footer anywhere, for
  instance at the end of the document, covers every page.
- To give a section its own footer from its first page, place the footer at the start of the
  section. A footer at the end of a multi-page section applies only from the page it lands on.

A page's bottom band is reserved before its content is laid out, when it is not yet known which
footer will land there. Each page therefore reserves room for the tallest footer that could still
fill it: the one carried over and every footer that has not landed yet. A shorter footer then sits
at the bottom of that space; once every footer has landed, pages reserve exactly their footer.

`hideOnFirstPage` keeps its meaning: page 1 of the document. An empty header or footer still
reserves its `height`; set `height` to `0` to switch a band off.

Every document the positional model accepted keeps its layout: two headers at the top are a
first-page variant with the second running to the end, and one footer anywhere covers every page.
`PageBandParityTest` proves this against the positional renderer.

**How it renders** (single pass; `PageBands.kt`, `PageBandElements.kt`):

1. **Collect.** The body render carries a `PageBandCollector` in `RenderContext.pageBands`. A page
   break emits a `SectionPageBreak` and starts a section; a header or footer emits a zero-height
   `PageBandAnchor` and registers a `PageBandOccurrence` with its section, whether it is at the
   section start, and its data scope (a loop gives one occurrence per iteration). Band content and
   band measurement render without the collector.
2. **Measure.** Each occurrence is measured with its own data scope (see auto-grow below).
3. **Schedule.** `PageBandSchedule` is a pure function of the occurrences. The margins function
   installed with `Document.setPageMargins { page -> … }` asks it for each page as iText creates
   the page: the pending `SectionPageBreak` says which section starts there, and every anchor
   drawn on an earlier page has recorded its landing page in `draw()` by then. It returns the
   header and the footers that could still fill the page, and the page reserves the tallest.
4. **Paint.** `PageBandEventHandler` runs when a page ends, once everything on it is drawn: it
   paints the header chosen when the page was created, and asks the schedule for the page's footer
   (`PageBandSchedule.footerOf`), which always fits the space the page reserved.

The iText behaviour this relies on is pinned by `PageBandItextProbeTest`.

**Releases cut against earlier defaults** (`RenderingDefaults` V1–V3) keep the positional model: at
most two root-level headers (first for page 1, second for pages 2–N) and one footer on every page,
with the renderer rejecting anything else. `RenderingDefaults.sectionPageBands` selects the model;
V4 turns it on.

### Header & footer band height (auto-grow)

A `pageheader` / `pagefooter` carries an optional `height` prop (e.g. `"60pt"`).
That height is a **minimum**, not a fixed clip: the band reserves
`max(configured height, measured content height)`. So increasing `height` adds
whitespace, content shorter than it is unaffected, and content **taller** than it
grows the band instead of being dropped. The decision and the options weighed
(clip, warn, reject, auto-grow) are recorded in
[ADR 0008](adr/0008-header-footer-height-minimum.md).

Why this matters: a header/footer is drawn as an iText overlay into a fixed
`Canvas` rectangle. If content overflows that rectangle, iText discards the
overflow — so a header sized smaller than its content (a letterhead with a logo,
an address block, several lines) would silently render blank. Auto-grow removes
that failure mode.

How it works — a small pre-pass before the real render:

1. **Measure** (`DirectPdfRenderer.measureBandHeights`). For each header
   and footer (each occurrence, with its own data scope, in the section model), build the exact content wrapper the event handler will draw
   (`buildBandWrapper`, shared with the handlers so measured == rendered) and lay
   it out via an iText **dry layout** (`measureBandContentHeight`:
   `renderer.layout(...)` into a tall area, read `occupiedArea.bBox.height` — draws
   nothing). The pass runs in a throwaway `PdfDocument` with its **own**
   `FontCache`, because `PdfFont`s are bound to a single document and must not leak
   into the real render. It runs only when the document has a header or footer, and
   any measurement error falls back to the configured/default height, so it can
   never make a previously-working render fail.
2. **Resolve.** The effective heights drive both the page's top/bottom band and the
   rectangle the band is painted into, so the reserved space and the drawn band always
   agree. In the section model the margins function reserves each page's band from the
   height of the occurrence the schedule chose; in the positional model
   (`resolveBandLayout` → `computeHeaderBands`) the running header sets the document
   margin and a page-1 spacer covers a taller first-page header.
3. **Render.** `paintHeaderBand` / `paintFooterBand` (shared by both models) set
   `OVERFLOW_Y/X = VISIBLE` on the band canvas as a safety net so content is never
   silently dropped even if a measurement edge case under-sizes the band.

### Address blocks vs. header/footer bands

An `addressblock` is a **page-absolute** element: its window is drawn at a fixed
page position by `AddressBlockEventHandler`, and an in-flow spacer reserves the
window's height in the **body** so body text clears it. `hoistAddressBlock` moves
the address block to the document root so the body owns that reservation.

Two consequences for bands, both handled so an address block authored _inside_ a
header/footer doesn't break the layout:

- **The graph is hoisted before the bands are measured and rendered.** Each render
  path hoists once (`renderDocument`) and passes that graph to band measurement,
  the band schedule, the event handlers and the body alike. So an address block
  nested in a header/footer is moved to the body and never renders inside the band
  — otherwise its ~window-height spacer would inflate the band with empty space.
- **The body reservation respects the real header height.** The address block
  reserves down to its window bottom **relative to** the page-1 body-content top:
  page margin + the effective band of the header that applies on page 1. The
  positional model passes it in `RenderContext.bodyContentTopPt`; the section model
  knows it only once every header is measured, so the address block registers a
  `PageBandCollector.onPageOneBodyTop` callback that sets its reservation then. The
  address block's aside renders without the collector, so it never ends the start of
  the first section. Under a header tall
  enough to already cover the window, the reservation shrinks to zero instead of
  always reserving the full window height from the raw `height` prop.

Note that an address block's fixed window position (`top`/`height`, in mm from the
page top) can still geometrically overlap a tall header — address blocks are body
elements and aren't _meant_ to live inside a header; the renderer just no longer
blows the layout apart when one does.

Code map: `HeaderFooterBand.kt` (`buildBandWrapper`, `measureBandContentHeight`,
`paintHeaderBand`, `paintFooterBand`), `PageBands.kt` (`PageBandCollector`,
`PageBandSchedule`), `PageBandElements.kt`, `PageBandEventHandler`,
`DirectPdfRenderer.kt` (`bandPlan`, `renderWithSectionBands`, `measureBandHeights`,
`resolveBandLayout`, `computeHeaderBands`, `hoistAddressBlock`,
`performRenderWithContext`), `PageHeaderEventHandler` / `PageFooterEventHandler`
(positional model), `AddressBlockNodeRenderer`, and `RenderContext.bodyContentTopPt`.

### Page Settings

```kotlin
data class PageSettings(
    val format: PageFormat = PageFormat.A4,
    val orientation: Orientation = Orientation.PORTRAIT,
    val margins: Margins = Margins()
)

enum class PageFormat(val width: Float, val height: Float) {
    A4(595f, 842f),      // points (72 per inch)
    LETTER(612f, 792f)
}
```

## Generation context

Every generated document records where it came from in its XMP metadata, so whoever holds the PDF
can tell which release, template and request produced it without asking Epistola: support can find
the release a customer's letter was rendered from, and an archive can index it. It is written with
PDF/A and without, under its own namespace, with the PDF/A extension schema that describes it
(`GenerationContextXmp`, `modules/generation`).

Namespace `https://epistola.app/ns/generation/1.0/`, prefix `epistola`:

| Property         | Type    | Value                                                            |
| ---------------- | ------- | ---------------------------------------------------------------- |
| `tenant`         | Text    | The tenant's key                                                 |
| `registry`       | Text    | The catalog's registry                                           |
| `namespace`      | Text    | The catalog's namespace                                          |
| `catalog`        | Text    | The catalog's key                                                |
| `template`       | Text    | The template's key                                               |
| `variant`        | Text    | The variant's key                                                |
| `release`        | Text    | The catalog release rendered; absent for a draft                 |
| `draft`          | Text    | The draft rendered, through an environment following it          |
| `draftLabel`     | Text    | The draft's name when it was rendered                            |
| `catalogVersion` | Text    | The id of the catalog version rendered, a release's or a draft's |
| `environment`    | Text    | The environment the request named                                |
| `request`        | Text    | The generation request's id; absent for a preview                |
| `batch`          | Text    | The batch the request belongs to                                 |
| `preview`        | Boolean | Whether the document is a preview                                |
| `renderedAt`     | Date    | When it was rendered: the `sys.render.time` the document shows   |
| `locale`         | Text    | The BCP 47 locale it was formatted with                          |
| `engine`         | Text    | The rendering engine string, as `EngineVersion` in the info dict |

A property without a value is left out. The values are the ones the request recorded when it was
accepted. A preview through the REST API (`/documents/preview`) of a release carries the context
with `preview` true and no request; the editor's preview of the working copy carries none.

**Never in it:** the submitted data, and the caller's `correlationId` and `context`, which often hold
a case number — a PDF travels further than its request did. Epistola does not keep the data needed to
render a document again for long (`epistola.partitions.retentionMonths`); the calling system keeps
its own submission, and the context tells it which release to send it to.

The properties are a published format. A change to one is a new namespace version, not an edit.

## Future: Additional Renderers

### HtmlRenderer (Kotlin)

Server-side HTML generation for:

- Web preview (via WebSocket)
- Email output
- HTML-to-PDF conversion

### HTML-to-PDF Backends

| Backend       | When to use                                 |
| ------------- | ------------------------------------------- |
| iText pdfHTML | Good CSS support, pure JVM                  |
| Playwright    | Complex CSS (flexbox, grid), needs Chromium |

### Async Job Queue

For high-volume or batch rendering:

- Submit job, get UUID
- Poll for status
- Download when complete

## Performance Expectations

| Renderer            | Simple Doc | Complex Doc |
| ------------------- | ---------- | ----------- |
| iText Core (direct) | 10-50ms    | 50-200ms    |
| iText pdfHTML       | 50-150ms   | 150-400ms   |
| Playwright          | 200-400ms  | 400-800ms   |

## Related Documentation

- [Roadmap](./roadmap.md) - Overall project phases
- [Interactive generation](./interactive-generation.md) - A person completes the data in a form first (alpha)
- [REST API](../modules/rest-api/) - Controllers implementing the `epistola-contract` OpenAPI surface
