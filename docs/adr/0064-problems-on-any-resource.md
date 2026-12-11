# ADR 0064: Problems on any resource, found by the checks a release runs

- **Status:** Proposed
- **Date:** 2026-12-11
- **Deciders:** Epistola team
- **Tags:** quality, catalog, release, data-types, texts, stencils
- **Supersedes:** section 6 of [ADR 0061](0061-resolving-data-contracts.md) (changing a data type
  shows its impact first), which was not built
- **Related:** [ADR 0044](0044-quality-results-keyed-by-content.md) (check results keyed by
  content); [ADR 0045](0045-locations-in-a-template.md) (locations);
  [ADR 0046](0046-quality-profiles-and-rules.md) (profiles and rules);
  [`docs/quality.md`](../quality.md); [`docs/catalog-versioning.md`](../catalog-versioning.md)

## Context

Resources in a catalog use each other: a template's data contract includes a data type, its
variants place stencils, a rich-text field offers standard texts, a text is written against a data
type. Within a draft these references are live. Changing one resource can leave another one wrong,
and saving the first checks only the first.

Standard texts are being built and are not merged yet (the `feat/standard-texts` branch, alpha). The
rules hold without them; they are named here because a text is the resource a changed data type
leaves behind most often.

Example. A data type `objection-case` has a field `reference`. Three texts hold the placeholder
`{reference}`, and a template's example data fills it. Someone renames the field to `caseNumber`
and saves. Nothing is refused. Later:

- the texts are refused when someone saves them, or when the catalog is released;
- the template's example no longer fits, which shows when someone previews with it;
- the release is refused, naming what it found in a message of its own.

Two things are missing.

1. **A place that shows what is wrong now.** The author learns it from a refused release, one
   message at a time.
2. **A way to see what a change did.** Nothing shows, after the rename, which resources it left
   behind.

Most of what is needed exists:

- **One reference index** knows every reference between resources, of every type, across catalogs.
- **The release already checks.** It validates the whole catalog, every stencil instance and every
  text, and refuses on what it finds. Each check throws its own refusal.
- **The quality ledger** ([`docs/quality.md`](../quality.md), alpha) is a list of problems per
  catalog, with ignores and comments. A result is stored under a key of what was read
  (ADR 0044), and that key already changes when something a variant refers to changes, so its
  findings show as outdated.

What the ledger cannot do today:

- hold a problem about anything but a template variant;
- check again when something a resource refers to changes;
- report what the release would refuse: its sources are separate code, and one of them repeats a
  rule of the release by hand (`StencilParameterQualitySource`).

ADR 0061 section 6 decided a preview for data types only: show, before saving, which contracts and
examples a change breaks. It needs a simulation of an unsaved resource per resource type, and it
would not cover texts, stencils or a moved dependency.

## Decision

Four rules.

1. **A check is written once, and returns what it finds.** The release runs the checks and refuses
   on the findings that block.
2. **A problem is about the resource that must change**, of any type, and names the resource that
   caused it.
3. **A change checks again what uses the changed resource.**
4. **Two places show the result:** the release page shows what blocks a release, always; the
   quality report shows everything.

### 1. A check returns findings

A content check lives in `epistola-core` and is a function: a resource in a catalog version, with
what it refers to resolved, gives a list of findings. A finding has a rule, a message, a place in
the resource, whether it **blocks a release**, and optionally the resource that caused it.

The release's checks become content checks: the catalog validation, the stencil instances
(`ReleaseStencilCheck`) and, with standard texts, the texts (`ReleaseTextCheck`). The release runs all of them, collects
every blocking finding and refuses once, naming each resource as a person names it ("Text
'Objection rejected'", not `resources/text/objection-rejected.json`).

Whether a rule blocks is decided in the code of the check. A profile (ADR 0046) may change how a
non-blocking rule is shown; it cannot make a blocking rule pass, and neither can an ignore.

### 2. A problem is about the resource that must change

A finding's subject is a resource in a catalog version: a template, a variant, a stencil, a text, a
data type, a theme. The subject is the resource an author opens to mend it:

| What is wrong                                          | Subject      | Caused by            |
| ------------------------------------------------------ | ------------ | -------------------- |
| A text's placeholder names a field that is gone        | the text     | the data type        |
| A template's example no longer fits its contract       | the template | the data type        |
| A variant's expression reads a field that is not there | the variant  | the template         |
| A stencil instance cannot fill a required parameter    | the variant  | the stencil          |
| A field offers a text key that no text has             | the template | none (it is missing) |

The ledger's key (ADR 0044) is computed per resource in a version instead of per variant: the
resource's content and, for each resource it refers to, the content that version resolves it to.
A variant stays a subject of its own.

"Caused by" makes the second missing thing cheap. A resource's page shows **the problems in what
uses it**: the findings whose cause it is. After the rename in the example, the data type's page
lists the three texts and the template.

### 3. A change checks again what uses the changed resource

Saving a resource in a draft schedules a check of the resource and of every resource in that draft
that reaches it through references. It uses the timer that a variant's save uses today, so a burst
of saves is checked once, a few seconds after the last.

Moving a dependency to another release schedules a check of what refers through that alias.
Importing or relocating resources schedules a check of them. A catalog's report has **Check
everything**, for whatever no trigger reached.

A release is never checked again: it does not change.

### 4. Two places show the result

- **The release page** lists every blocking finding of the draft before the button is pressed. It
  runs the checks directly and stores nothing, so it works with the quality feature off.
- **The quality report** stores and shows every finding, blocking or not, of every resource type,
  filtered as today. A quality source in `epistola-quality` runs the content checks and submits
  what they return; `StencilParameterQualitySource` goes.

Core still never calls quality. Quality calls core's checks, as it calls core's queries.

### The first new rules

| Rule                                                              | Blocks a release |
| ----------------------------------------------------------------- | ---------------- |
| An example of a template or a data type does not fit its schema   | yes, as today    |
| A text's placeholder names no simple field of its data type       | yes, as today    |
| A field offers a text key that no text has                        | yes              |
| A stencil instance does not fit its stencil                       | yes, as today    |
| A variant's expression or binding reads a field that is not there | no               |
| A field offers a tag that no text carries                         | no               |

Three of the blocking rules are what a release refuses today. The fourth, a missing text key, is
refused today when the reference is made or the text is deleted; at a release it is new for a
reference that was already left dangling.

## How the example goes

1. The author renames `reference` to `caseNumber` on the data type and saves.
2. A few seconds later the data type's page shows: 4 problems in what uses this. Three texts, one
   template.
3. The release page shows the same four as blocking.
4. The author opens each text and replaces the placeholder. Each save checks that text again, and
   its problem goes.
5. The author corrects the template's example. Nothing blocks, and the release goes through.

## Considered options

- **A. Check the draft after a save (chosen).** One mechanism for every resource type. It cannot
  disagree with the release, since it runs the release's checks. A change is seen after it is
  saved, which is safe: nothing in a draft reaches a caller before a release, and a draft change
  can be undone.
- **B. Preview before saving** (ADR 0061 section 6). The author sees the damage before doing it.
  It needs a simulation per resource type and covers neither a moved dependency nor an import.
  It can be added later for data types if seeing it after the save proves too late.
- **C. A new page for problems, beside quality.** Two lists of what is wrong, with two sets of
  ignores and comments. Rejected.
- **D. Refuse the save of the changed resource.** A data type could then not change while anything
  uses the changed field, so a rename would need every text edited first, against a field that is
  not there yet. Rejected.

## Later

- A preview before saving (option B).
- Moving references when a field is renamed.
- One list for the whole tenant.
- A trend over time.

## Consequences

- `ReleaseCheck` changes from "throw when not satisfied" to "return findings". The catalog
  validation's findings are mapped to resources and named for people.
- The quality tables get a subject that is any resource. A forward migration; the feature is alpha
  and may break in a minor release.
- ADR 0044's key function takes a resource type and key. ADR 0045's locations get a form for a
  place in a text (which language, which paragraph).
- A save schedules more work: one check per resource that uses the saved one. A widely used data
  type can mean hundreds. The timer already spreads and collapses it; a limit per save may be
  needed.
- The release page does more work when opened: the checks run over the draft.

## Open questions

- **Quality is off by default.** With blocking problems in it, should the report be on for
  everyone, with only the language checks staying alpha?
- **How far "what uses it" reaches.** Through data types that include data types it must follow the
  chain. Whether it follows a stencil placed in a stencil in a template is to be measured.
- **The limit per save**, and what the author sees when it is reached.
