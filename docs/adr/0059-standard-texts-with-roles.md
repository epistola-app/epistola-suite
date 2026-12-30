# ADR 0059: Standard texts with roles

> **Status:** Proposed: the direction of 2026-12-30, to be tested on real texts before it is
> built. The feature remains alpha behind its toggle. The code on the feature branch still follows
> the version of 2026-12-29.

- **Date:** 2026-12-30 (the sixth design; every earlier one, and why it was dropped, is under
  [How we got here](#how-we-got-here))
- **Deciders:** Epistola team
- **Tags:** texts, catalog, data-types, variants, rich-text, generation, expressions
- **Related:** [ADR 0062](0062-stencil-parameters-from-a-data-type.md) (finding a field of the same
  data type, used here to suggest bindings);
  [`docs/data-contracts.md`](../data-contracts.md#data-types)
  (data types); [`docs/locale.md`](../locale.md) (the document's language); contract ADR 0009 (data
  types, two versions of one data type are two types); #1564 (expressions in supplied rich text)

This record keeps its history on purpose. The feature was designed six times, and each design lost
on one of the same three tensions. A squash merge keeps only the last version, so the earlier ones
are written down here, so that nobody proposes one of them again without knowing why it was dropped.

## Context

Someone who prepares a letter for a case should not write its recurring paragraphs again each
time. The organisation keeps approved paragraphs. A case worker picks one, changes it for the case,
and the letter shows the case's details in it: "We have reconsidered case BZ-2026-0142 and agree
with you, Ms Jansen, because …".

Four people are involved:

| Person                | Does                                                                     | Knows                                 |
| --------------------- | ------------------------------------------------------------------------ | ------------------------------------- |
| The text writer       | writes and maintains the approved paragraphs                             | the wording; not templates, not JSON  |
| The template designer | builds a letter: layout, data contract, which fields take texts          | the template and its data             |
| The client builder    | builds the system that sends the case's data and calls Epistola          | their own data, the API               |
| The case worker       | prepares one letter: picks texts, edits them, fills in what is left open | the case; nothing of how it is stored |

What we know about its use:

- A field of a letter may take a few texts or hundreds. A form may show the whole library or only
  the texts that are relevant.
- Texts are mostly written by people who do not open the template editor.
- One text is relevant to many templates, often in other catalogs, whose data is shaped
  differently: one keeps the applicant at `case.applicant`, another at `requester`, a third not at
  all.
- An organisation has one set of data types for its work (a person, an address, a kind of case).
  Templates and texts are both built on it, but not every template uses every type.
- A field's value is rich text, which the case worker edits freely. A text, once picked, is theirs.

## The tensions

Every design so far has been a different trade between these three. They are the reason the
feature is hard, and the test for any new proposal.

1. **Reusable against predictable.** A text should serve many templates whose data differ. A
   letter must come out the same every time, and its author must be able to see what it will say.
   The more a text adapts itself to a template, the less anyone can predict what it prints.
2. **Powerful against safe and checkable.** Placeholders need more than single values: a
   salutation that depends on a value, a list in a sentence, a formatted date. That means
   expressions. An expression in a letter's data comes from outside and runs inside Epistola, so it
   must be limited and checked. An expression kept in a text is written and released by the
   organisation, but then the data has to point to it.
3. **Automatic against explicit.** Epistola can find where a text's data sits in a template by its
   type. That saves the designer work, but nobody sees it happen, and it guesses wrong with two
   fields of one type, with lists, or with a contract based on the type. A mapping by hand is clear,
   but it is work, and it must not be work per text.

Two more forces apply to every design:

- **The amount of code.** Each version added machinery: path rebasing, a type search, trust modes,
  exact-match checks. A design that needs a lot of code to stay safe is a sign the safety is in the
  wrong place.
- **Upgrades follow releases.** A catalog takes a new version of another catalog's resources by
  moving its dependency in a new release. Texts are no exception (decided 2026-12-30).

## Decision so far

Six rules.

1. **A text names the roles it needs, and keeps its own expressions.** A role is what the text is
   about: "the applicant", "the case". Each placeholder reads one role, or is a blank.
2. **A template binds roles explicitly, once per field.** The field's offer says where in the
   template's data each role is. The editor suggests the bindings; the designer decides.
3. **What cannot be mapped is a blank before anyone picks the text.** When a field's texts are
   retrieved, Epistola already knows per placeholder whether the template's data can give it: a
   placeholder that can never be filled arrives as a blank, one that can as a value, marked when the
   data sent lacks it. The text is still offered. Lenient, not refused.
4. **The letter's data holds references, never code.** A value in a letter names the text and the
   placeholder it came from. Epistola works out what it prints when the letter is generated.
5. **Texts change by release.** A letter reads a text at the version its template's release pins.
   A new version of a text reaches a template only when its catalog moves the dependency.
6. **The letter's language and attributes pick the wording.** Unchanged from the earlier version:
   one text, alternatives keyed by attributes, `system.locale` always among them, no fallback.

### 1. A text names roles and keeps its expressions

```jsonc
// text "objection-upheld", in catalog "legal"
{
  "type": "text",
  "key": "objection-upheld",
  "name": "Objection upheld",
  "tags": ["explanation", "upheld"],
  "roles": {
    "case": { "label": "The case", "type": { "$ref": "epistola:dataType/objection-case" } },
    "applicant": { "label": "The applicant", "type": { "$ref": "epistola:dataType/person" } },
  },
  "placeholders": [
    { "id": "case-reference", "label": "Case", "role": "case", "expression": "reference" },
    {
      "id": "salutation",
      "label": "Salutation",
      "role": "applicant",
      "expression": "(gender = 'f' ? 'Ms ' : gender = 'm' ? 'Mr ' : '') & lastName",
    },
    { "id": "reason", "label": "Reason" },
  ],
  "alternatives": [
    {
      "attributes": { "system.locale": "en" },
      "content": "We have reconsidered case {case-reference} and agree with you, {salutation}, because {reason}.",
    },
    {
      "attributes": { "system.locale": "nl" },
      "content": "Wij hebben zaak {case-reference} opnieuw beoordeeld en geven u gelijk, {salutation}, omdat {reason}.",
    },
  ],
}
```

- `{salutation}` is shorthand for a placeholder node in the alternative's rich text, naming the
  placeholder by `id`. The wording names a placeholder; the text says once what it is, so every
  alternative reads the same value.
- **A placeholder with a `role`** has an expression, read against that role's object, and may have
  a `format` and say that it may be empty (`optional`). **A placeholder without a role** is a blank
  for the case worker.
- **A text without roles** has only fixed words and blanks, and fits every field.
- **The expression is the text writer's**, released with the text. Most writers never type one:
  the text's page offers the role type's fields by their title, and picking one makes the
  placeholder. Writing an expression is the advanced choice.
- Formats are those of the earlier version: `date`, `date-time` (the letter's language, or a
  pattern), `number` (the language's separator, or a picture), `boolean` ("yes"/"no" in the
  language), `uppercase`, `lowercase`, `capitalized`.

**What a role's type is for.** It describes what the text expects, and is used while authoring:
the text's page lists its fields, and the template editor suggests bindings from the contract's
fields of that type. It does **not** decide whether a text is offered, and the template's data does
not have to use the type at all: a binding to anything with the fields the expressions read works.

### 2. A template binds roles once per field

```jsonc
"case": { "$ref": "epistola:dataType/objection-case" },
"explanation": {
  "$ref": "https://epistola.app/schemas/richtext-block-v2.json",
  "x-epistola-texts": {
    "sources": [{ "catalog": "legal", "tags": ["explanation"] }],
    "roles": { "case": "case", "applicant": "case.applicant" }
  }
}
```

- **`sources`** say which texts the field offers, as in the earlier version: each source a
  declared catalog alias (or the own catalog) with text keys and tags, sources a union. Texts may
  live in any declared catalog.
- **`roles`** maps a role name to an expression **relative to the field's parent object**. For a
  field inside a list, `decisions[].note`, the binding `"case.applicant"` reads the applicant of the
  same item, so there are no list positions anywhere. `$$` reaches the root.
- **The bindings are per field, not per text.** Every text the field offers that names the role
  `applicant` reads the same object. A new text with the same roles needs no change to the
  template.
- **The editor suggests, the designer decides.** For a role whose type the contract has once, the
  editor proposes that field (the rule of ADR 0062). Two fields of the type, or none, and the
  designer picks or writes the binding. The suggestion is written into the contract; nothing is
  found at runtime.

### 3. What cannot be mapped is a blank before anyone picks the text

A text is offered when a source selects it and it has an alternative for the letter's language and
attributes. Whether its roles are bound does not decide that. It decides what each placeholder is
when the text is retrieved (`getTextOptions`, the form):

| The placeholder                                             | Known from           | Arrives in the content as                  |
| ----------------------------------------------------------- | -------------------- | ------------------------------------------ |
| reads a role the field does not bind                        | the template release | a `blank` node: nothing can ever fill it   |
| reads a bound role, but a field its path names is not there | the template release | a `blank` node, for the same reason        |
| reads a bound role, and the data sent has a value           | the data sent        | a `value` node, with the value for display |
| reads a bound role, and the data sent has no value          | the data sent        | a `value` node marked `missing`            |
| is a blank in the text                                      | the text             | a `blank` node                             |

- **The case worker sees the difference before picking.** A blank is theirs to type. `missing`
  means the value comes from elsewhere: another part of the form, or data that arrives later. It
  is evaluated again when the letter is generated.
- **The first two rows need no data.** They follow from the field's bindings, the contract and the
  text at its pinned version, all fixed by the template's release. The release works them out once
  per field and text, as part of its check; retrieval only adds what the data sent says.
- **A summary per text**, for the picker: how many values were found, how many are missing and
  how many blanks are left. A form may show it, and a client may hide texts that leave too much to
  type.
- **"Not there" is certain only for a plain path**, such as `lastName`, compared with the schema
  of what the role is bound to. A longer expression, such as a salutation, is known only by
  running it: on the data sent, or else on the release's data examples. Without either, it counts
  as mappable. (Under option B every binding is a whole expression that is there or not, so B has
  no such limit.)

Lenient was chosen over refusing or hiding the text: missing data is normal in a letter, and a
blank says what is missing. The cost is that a role name that differs between a text and an offer
(`applicant` against `requester`) gives blanks. They show as blanks when the text is retrieved,
and the template's release warns about them (see [What is checked](#what-is-checked)).

### 4. The letter's data holds references, never code

A field that offers texts is a `richtext-block-v2` field: `richtext-block-v1` plus three things.

| Added                    | What it is                                                                             |
| ------------------------ | -------------------------------------------------------------------------------------- |
| a `value` inline node    | `{ text, catalog?, id, label }`: placeholder `id` of a text; Epistola fills it in      |
| a `blank` inline node    | `{ label }`: a place the case worker still has to fill in; a value with one is refused |
| `attrs.texts` on the doc | the texts the value was based on, `{ "text": …, "catalog": … }`, for counting only     |

```jsonc
{
  "type": "doc",
  "attrs": { "texts": [{ "text": "objection-upheld", "catalog": "legal" }] },
  "content": [
    {
      "type": "paragraph",
      "content": [
        { "type": "text", "text": "We have reconsidered case " },
        {
          "type": "value",
          "attrs": {
            "text": "objection-upheld",
            "catalog": "legal",
            "id": "case-reference",
            "label": "Case",
          },
        },
        { "type": "text", "text": " and agree with you, " },
        {
          "type": "value",
          "attrs": {
            "text": "objection-upheld",
            "catalog": "legal",
            "id": "salutation",
            "label": "Salutation",
          },
        },
        { "type": "text", "text": ", because " },
        { "type": "blank", "attrs": { "label": "Reason" } },
        { "type": "text", "text": "." },
      ],
    },
  ],
}
```

When the letter is generated, Epistola fills each `value` node: it finds the text at the pinned
version, the placeholder by `id`, the role's binding on the field's offer, evaluates the binding
relative to the field's parent, then the placeholder's expression against that object, and applies
the format. A value node whose role is no longer bound, after the template's catalog has moved on,
is treated as a blank left in (see [Open questions](#open-questions)).

- **No expression travels in the data.** Every expression that runs was written in a text or a
  template and released with its catalog. There is no trust mode, no allow-list, and no check that
  an expression in the data matches one of a text.
- **The letter prints the data it is generated with.** A value that changes between picking the
  text and generating the letter is the new value.
- **A required value with no data refuses the letter**, naming the placeholder, as a blank left
  in does. The case worker saw it marked `missing` when picking the text, and may replace the
  value by their own words; then nothing is required any more.
- **The case worker edits freely** around values, and may delete one. A value node cannot be
  edited into something else; it can only be replaced by words.
- Text in a v2 value is printed as written: `{{…}}` in a text node is never evaluated.

### 5. Texts change by release

A text is read from the release of its catalog that the template's catalog pins in its
dependencies. A new version of a text, a fixed typo or a changed expression, reaches a template
only when the template's catalog moves that dependency in a release of its own. This is how every
other shared resource works, and the organisation reviews the change as part of that release.

- A letter, a draft and a preview all read the text at the version of the release they are
  generated with.
- A text writer cannot change what released letters print, by design.

## What a role is: an object of a data type

Decided on 2026-12-30: **A**. The two answers that were weighed kept rules 2 to 6, and differed in
where the logic of a placeholder lives.

|                                 | A. A role is an object of a data type                                | B. A text only has single values                                               |
| ------------------------------- | -------------------------------------------------------------------- | ------------------------------------------------------------------------------ |
| The text says                   | `roles: { applicant: { type: person } }`, placeholders read the role | `values: [{ id: "salutation", label, format }]`, nothing about data            |
| The template binds              | one expression per role: `applicant: "case.applicant"`               | one expression per value name: `salutation: "…gender…lastName"`                |
| Where "Ms Jansen" is worked out | in the text, once                                                    | in every template that offers it                                               |
| A new text with a new value     | works if it uses a bound role                                        | is a blank in every template until each offer binds the new name               |
| The text writer                 | sees the type's fields, may write an expression                      | writes plain words and value names; no data at all                             |
| Ties between catalogs           | the text's catalog depends on the data type's catalog                | none                                                                           |
| Closest earlier version         | the version of 2026-12-11, with explicit bindings                    | the version of 2026-12-09 (names on the field), but lenient and once per field |

**Why A.** B moves the logic back into every template, which is what the first version
did, and a new value name means editing every template. The objection to A was the cost of a new
release when a data type changes; rule 5 makes that the normal way of working rather than a cost.

## What each person sees

**The text writer**, on the text's page: the roles once (a label and a type), a tab per language or
attribute set, plain writing, and a button that inserts a field of a role by its title, or a blank.
A placeholder's settings show its label, its format and whether it may be empty; its expression is
under Advanced.

**The template designer**, selecting a rich-text field: **Allow standard texts**, a source picker,
and a list of the roles the offered texts name, each with its suggested binding and a picker to
change it. A role no offered text uses is not shown; a role left unbound says that its placeholders
will be blanks.

**The case worker**, in the form: one editor. A picked text is inserted at the cursor with the
case's values in it, as chips that show their label on hover. A blank shows its label to type
over. They never see an expression, a key or a role.

**The client builder**:

- A system without a person sends rich text and data, as today.
- A client with a screen of its own asks for a field's texts (`getTextOptions`) with the data it
  has. Each text comes back with what can and cannot be mapped already decided (rule 3) and a
  summary of it. The client shows the values for display, the missing values and the blanks, and
  puts the content, with `value` and `blank` nodes, into the field's value.
- A client that uses Epistola's form does nothing.

## What is checked

- **Saving a text:** each placeholder defined once, with a label; a role it reads is declared; its
  expression can be read; a pattern only for a date or a number; each placeholder its wording names
  is defined; each alternative has a BCP 47 `system.locale` and no other alternative a letter could
  get as well.
- **Releasing a catalog with templates:** sources are valid and their aliases declared; every
  listed text exists; a binding can be read. The release works out, per field and offered text,
  which placeholders cannot be mapped (rule 3), and keeps it for retrieval. Warnings, never
  refusals: a role an offered text names that the field does not bind; a placeholder whose plain
  path the bound field's schema lacks, or whose expression gives nothing on the data examples. A
  data example holds no blank and no `value` node whose text or placeholder is unknown.
- **Generating a letter:** every `value` node names a text and placeholder that exist at the pinned
  version; no blank is left.

## Changing this later

This design will be fine-tuned once real texts and letters use it. These rules keep that from
breaking what exists.

1. **The letter's data stays minimal.** It is the one part that cannot be upgraded: it lives in
   drafts, waiting requests and clients' own systems. It holds only `value` nodes
   (`{ text, catalog, id, label }`), `blank` nodes and `attrs.texts`. What is likely to be tuned
   lives elsewhere: expressions, formats and bindings are released catalog content, and the mapping
   of rule 3, the picker's summary, warnings and suggestions are behaviour of the server. Those
   change without touching a stored letter.
2. **Additive by default.** A new feature is a new optional field or a new node type, so data
   that exists never holds it and nothing that exists changes its meaning. A change that must break
   gets a new schema id beside the old one, and both stay readable (contract ADR 0009: built-in
   schema ids are versioned).
3. **Texts are upgraded in the catalog, not in every reader.** If the text resource's format must
   break, importing or upgrading the catalog converts old texts once, as other resources are
   converted between wire versions. Readers know only the current shape.
4. **A golden set guards it.** Real (anonymised) texts, each with letter data and the output it
   must give, are kept as test fixtures in the contract's conformance tests and in the suite. A
   change that alters the output of a stored letter, or refuses a text that exists, fails the
   build.
5. **Alpha until the golden set has survived changes.** The feature stays alpha, where a minor
   release may still break it, until the golden set has been through a few changes; then beta,
   from where rules 1 to 4 carry it.

## Open questions

- **The identity of a text in a letter.** `catalog` in a `value` node is an alias of the template's
  catalog. Renaming the alias, moving the text to another catalog, or a newer release without that
  text or placeholder, or no longer binding its role, breaks a letter written before. Refuse at
  generation with a named error, and warn in the release that upgrades the dependency? Or the
  answer to retrieving texts names the release it came from, and the letter is generated with
  that release. This concerns letter data that waits between picking and generating (a draft, an
  interactive request, a client that sends later), never a generated document.
- **Data type versions across a diamond.** A text's role may pin `person` 2 while the template's
  contract uses `person` 3 (contract ADR 0009: two types). The binding is not judged by type, so it
  works if the fields are there; the suggestion in the editor does not find it.
- **Real texts.** The design has been tried on a demo only. Ten to twenty real (anonymised) texts
  written in this shape are the next test, before building.
- **Tags are free words.** Is a list of known tags per catalog needed?

## How we got here

Six designs. Each row says what the design was, what it got right that later versions kept, and
the tension it lost on.

| Date       | The design                                                                                                                                                         | Kept                                                                            | Dropped because                                                                                                                                                                   |
| ---------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 2026-12-08 | Pilot: a text resource with path placeholders, a mapping of paths or fixed values per field                                                                        | a text is its own catalog resource                                              | It worked in the demo, but the walk-through of its decisions became too complicated to reason about; we started again from step 1.                                                |
| 2026-12-09 | Named values on the template's contract field (`x-epistola-values`), texts listed by key                                                                           | texts offered per field                                                         | Explicit but not reusable (tension 1): every field defined every name, a new text meant editing every template, a language was a text.                                            |
| 2026-12-11 | A text written against a data type, paths into it; offered when the contract has a field of the type; picked text copied into the data with paths, filled at print | the data type, alternatives per language                                        | Safe but not powerful (tension 2): data held no expressions, so a placeholder was one value and derived values had to come from the client. Automatic (tension 3): found by type. |
| 2026-12-16 | A `standardText` block in the field naming a text by key, filled when the letter was sent in, marks for edited values                                              | Epistola fills values, not the client                                           | Two formats for one field, values frozen when sent in, and the block was the only way to say which text was used.                                                                 |
| 2026-12-29 | The text handed out as rich text with expression nodes, rebased to the field's place; modes `none`, `texts`, `any`                                                 | rich text in the field, `blank` node, `attrs.texts`, alternatives by attributes | Powerful but not safe (tension 2): code in the data needed modes, an exact-match check, `$eval` off and a memory budget. Implicit (tension 3): the type search. Too much code.    |
| 2026-12-30 | This record: roles in the text, bindings in the template, references in the letter                                                                                 | —                                                                               | —                                                                                                                                                                                 |

### The versions in more detail

**The pilot (2026-12-04 to 08).** Texts were first imagined as stencils, then as a resource of
their own because stencils are written in the template editor and have no languages. The pilot gave
a text placeholders as paths, and a field a mapping of paths or fixed values. It ran in the demo
and in the generation form. The decisions it raised (where a path resolves, what a missing value
does, which language) were walked through one by one, and the walk-through grew too complicated.

**Named values on the field (2026-12-09).** The template's contract field defined values by name,
each a JSONata expression, and listed texts by key. A text's placeholders named a value. It was
explicit and safe, but a text could only be used where every template had defined every name it
used, and a new text meant editing templates. Each language was a separate text.

**A text on a data type (2026-12-11).** The text was written against one data type, its
placeholders paths into it. A template offered it when its contract had a field of that type; the
path was prefixed with the field's path when picked, and the text went into the letter's data with
its paths, filled at print. No mapping. It failed on power: data from outside held no expressions,
so "Ms Jansen" or a list in a sentence had to be sent by the client. And the type search was the
first appearance of the automatic-against-explicit problem: two fields of a type offered the text
twice; a list needed positions.

**A list of parts, then a `standardText` block (2026-12-13 to 16).** To keep code out of the data,
the field's value named a text by key (first as a list of parts, then as a block in the rich text),
and Epistola filled it in when the letter was sent in, with marks for the values of an edited
paragraph. It made a rich-text field hold two formats, which every client, the form, the editor and
the renderer had to handle; it froze values when the letter was sent in; and plain rich text could
not say which text it came from. A side idea raised then, **slots** (a template defines places to
fill beside its data), was left undecided.

**Expression nodes in the data (2026-12-29).** The answer to frozen values was the template's own
expression node, allowed in the letter's data. Getting there, the text's expressions were rebased
to the field's place in the data. To keep it safe it needed a mode per field (`none`, `texts`,
`any`), a request that could lower it, an exact match of every expression in the data against the
rebased expressions of the offered texts, `$eval` switched off, a cap per value, and a memory budget
before `any` could be allowed. It still found the field by type. Discussing the suite side, the
data-to-text mapping, its implicitness and the amount of code needed were judged wrong in
principle, not in detail.

### What changed with this version

- Code leaves the data. The letter holds references, and the expressions stay in released texts.
  The modes, the exact-match check, the allow-list and the rebasing go.
- The type search goes. Bindings are explicit, written once per field, suggested by the editor.
- Lenient matching replaces "not offered" for data a template lacks, and it is decided when the
  texts are retrieved: what cannot be mapped arrives as a blank, so the case worker sees it before
  picking, not in the printed letter.
- Upgrades of texts follow releases (rule 5), which also answers the cost raised against tying a
  text to a data type.

## Considered options

Options weighed along the way that are not a version above.

| Option                                                       | Why not                                                                                                     |
| ------------------------------------------------------------ | ----------------------------------------------------------------------------------------------------------- |
| The client keeps the texts and sends rich text               | Every client builds a library, and Epistola's own form has none.                                            |
| Paragraphs in the template, shown by a condition             | Works for a few fixed paragraphs. With hundreds, every new text means editing templates.                    |
| Texts as stencils, placed by a block that the letter names   | Stencils are written in the template editor, have no languages, and a letter's data would choose structure. |
| A text returned filled in, values as words                   | The letter prints the values of the moment the text was picked.                                             |
| Expressions in data written as `{{…}}` in text               | Cannot be told apart from a person's words.                                                                 |
| Derived fields on data types, so texts only need paths       | Every derived value becomes a change to a shared data type and a release of it; too much hassle.            |
| Refusing or hiding a text whose roles a template cannot bind | Missing data is normal in a letter; a blank says what is missing.                                           |
| A text follows the latest release of its catalog             | Letters would change without a release of the template; upgrades follow releases everywhere else.           |

## Consequences

- **The letter's data never holds code.** Generation evaluates only released expressions, so
  expressions from data need no trust machinery.
- **A text writer's change reaches letters only through a release** of each template's catalog.
- **A template designer binds roles once per field**, not per text, and sees which texts would
  print blanks.
- **A role name is a shared word** between texts and offers. Texts that mean the same thing must
  use the same role name; drift shows as blanks and release warnings.
- **Rendering needs the text at the pinned version**, so a value is resolved from the catalog
  release, not from the data alone.
- **The contract's wire forms change again**, all of them unreleased: `richtext-block-v2` loses the
  expression node and gains a `value` node; a text gains `roles`; `x-epistola-texts` loses
  `expressions` and gains `roles`; generation requests lose `expressions`.
- The feature stays alpha behind its toggle.

## Later

- **A page that shows where a text was used**, from `attrs.texts`.
- **A field that takes texts as they are only**, for wording that may not be edited.
- **Slots**, if the data contract turns out to be the wrong place for an offer.
- **Checking that an expression reads fields its type has**, for templates and texts alike
  (issue #1581).
