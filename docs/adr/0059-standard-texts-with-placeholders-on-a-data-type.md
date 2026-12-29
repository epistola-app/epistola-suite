# ADR 0059: Standard texts with placeholders on a data type

> **Status:** Proposed design; the feature remains alpha behind its toggle.

- **Date:** 2026-12-16 (rewritten; the version of 2026-12-11 let a text travel in the letter's data);
  amended 2026-12-29: every placeholder that reads data is an expression (see "Amended")
- **Deciders:** Epistola team
- **Tags:** texts, catalog, data-types, variants, rich-text, generation
- **Related:** [ADR 0062](0062-stencil-parameters-from-a-data-type.md) (finding a field of the same
  data type, reused here); [`docs/data-contracts.md`](../data-contracts.md#data-types) (data
  types); [`docs/locale.md`](../locale.md) (the document's language);
  [`docs/stencils.md`](../stencils.md); contract ADR 0009 (data types)

## Context

Someone who prepares a letter for a case should not write its recurring paragraphs again each
time. The organisation keeps approved paragraphs. A case worker picks one, changes it for the
case, and the letter shows the case's details in it.

What we know about its use:

- A field of a letter may take a few texts or hundreds. A form may show the whole library or only
  the texts that are relevant.
- Texts are mostly written by people who do not open the template editor.
- An organisation has one set of data types for its work (a person, an address, a kind of case).
  Templates and texts are both built on it.

Two versions were built on a branch, behind the `standard-texts` toggle. Neither was merged.

**The first** defined a text's values by name on the template's data contract, with an expression
per name per field, and listed a field's texts by key. Every field defined every name, a new text
meant editing every template, and each language was a separate text.

**The second** wrote a text against a data type, which stays. A picked text was copied into the
letter's data with its placeholders, and filled in when the letter was printed. Building and
reviewing it showed five problems, all from the text travelling through the client as data:

1. **A text can only do what is safe in data.** Data from outside holds no expressions (#1564),
   so a placeholder could be no more than one value. Lists and wording that depends on a value
   could never be added.
2. **Derived values had to come from the client**: a salutation, a full name. A new text that
   needs a new one needs a new release of the client.
3. **A client had to carry our content and show our placeholder**, or lose the checks.
4. **Nobody knows which text a letter used.**
5. **The letter's data refers to itself**, and a refusal for a missing value came when the letter
   was printed, not when it was sent in.

## Decision

Five rules. The first three are those of the second version.

1. **A text is written against a data type.** A placeholder is an expression over that type,
   or a blank.
2. **A template can offer a text when its data contract has a field of that type.** Nothing is
   mapped; Epistola finds the field by its type.
3. **The letter's language picks the wording.** A text is one item with content per language.
4. **The letter names its texts; Epistola fills them in.** The field stays rich text, and a
   standard text is a block in it. A text leaves Epistola with its values filled in and marked,
   and never with a path or an expression in it.
5. **A text is filled in when the letter is sent in**, and what was filled in is kept with the
   letter.

### 1. A text is written against a data type

```jsonc
// text "objection-upheld"
{
  "type": "text",
  "key": "objection-upheld",
  "name": "Objection upheld",
  "tags": ["explanation", "upheld"],
  "dataType": { "$ref": "epistola:dataType/objection-case" },
  "alternatives": [
    {
      "language": "en",
      "content": "We have reconsidered case {caseReference} and agree with you, {applicant.name}.",
    },
    {
      "language": "nl",
      "content": "Wij hebben zaak {caseReference} opnieuw beoordeeld en geven u gelijk, {applicant.name}.",
    },
  ],
}
```

`{applicant.name}` is shorthand for a node in the text's rich text (`text-content-v1`). Authored
content and letter data have separate schemas: only authored content may hold expressions;
letter data uses `richtext-block-v2` references and marks. A placeholder is one of two:

| Placeholder                     | In the text's content                                                                                       |
| ------------------------------- | ----------------------------------------------------------------------------------------------------------- |
| an expression over the type     | `{ "type": "field", "attrs": { "id": "applicant-name", "label": "Name", "expression": "applicant.name" } }` |
| a blank for the letter's writer | `{ … "attrs": { "id": "reason", "label": "Reason" } }`                                                      |

- **Every placeholder has an `id`**, unique in its alternative. It is how a letter refers to the
  placeholder (rule 4).
- **Every placeholder has a label**, which the text's author gives. An expression may also have a
  `format` and say that it may be empty (`optional`); a blank has neither.
- **A text does not get a data type of its own.** Its author picks the one of the organisation
  that has what the text needs, and the smallest that does: a text about an `organisation` fits
  more templates than one about an `objection-case`.
- **A text without expressions needs no data type**, and fits every field.
- A text's data type is one of its own catalog, or of a catalog its catalog declares.

**What a text may contain:**

| A text may contain                         | Example                                  | How                    |
| ------------------------------------------ | ---------------------------------------- | ---------------------- |
| fixed words                                | "We apologise for the delay."            | written                |
| single values, with a format               | "on 2 October 2026"                      | a field and a format   |
| a blank for the person who writes a letter | "because of [reason]"                    | a blank                |
| a list in a sentence                       | "the objection, the mandate and the map" | an expression          |
| wording that depends on a value            | "Mr" or "Ms"                             | an expression          |
| a sentence or a table per item of a list   | one line per document received           | never: a template does |

**An expression** is the expression language of a template, read against the field of the
text's data type. A single field is the expression `applicant.name`; a list or wording that
depends on a value is a longer one. It is safe because only Epistola ever reads it: it is in the
text, and never in a letter's data. It is evaluated on the server only; no client resolves one.

- An expression says whether its result **may be empty** (`optional`). Without it a value is
  required.
- Most authors never write one. The text's page offers the data type's fields by their title.
  Picking one inserts its path as the expression, its title as the label, whether the data type
  requires it as `optional`, and a format that fits its type. These are copied once: a title
  changed in the data type later does not change the text. Writing an expression is the advanced
  choice.

**A format** says how the result is printed. Without one it is printed as text.

| Format                                  | Prints                                                       |
| --------------------------------------- | ------------------------------------------------------------ |
| `date`, `date-time`                     | `2 October 2026`, in the letter's language, or by a pattern  |
| `number`                                | with the language's decimal separator, or by a picture       |
| `boolean`                               | "yes" or "no", in the letter's language                      |
| `uppercase`, `lowercase`, `capitalized` | the text in capitals, in lower case, or with a first capital |

### Amended: one kind of placeholder that reads data

The design of 2026-12-16 had a third kind, a value of the type, `{ "id", "path": "applicant.name" }`,
whose label, type, formats and whether it may be empty came from the data type. Saving checked that
the path was a single field of the data type and that the format fitted it.

Building it gave two forms for one thing: a field is also a one-word expression. Each layer (the
content's schema, filling in, the text's page, the options) handled both. They are one now: a value
is an expression with a label, and the text's page fills that in for a field it offers. The `path`
form is refused, not read; no Epistola release ever wrote it.

What this costs: saving no longer checks that an expression reads fields its data type has, only
that it can be read. A template's expressions are checked the same way. Removing or renaming a
field of a data type is a breaking change of that data type, as it is of a template's data
contract, so it needs a new major release. A letter whose expression then finds nothing where a
value is required is refused when it is sent in (rule 5).

### 2. A template offers a text when its contract has a field of that type

A field of the template's data contract says that it takes texts, and which. The contract is the
one authoritative configuration, shared by every variant; the canvas and the contract editor edit
that same configuration. It is an enforceable input rule, not just a suggestion for the picker.

```jsonc
"case": { "$ref": "epistola:dataType/objection-case" },
"explanation": {
  "$ref": "https://epistola.app/schemas/richtext-block-v2.json",
  "x-epistola-texts": {
    "sources": [
      { "catalog": "legal", "texts": ["objection-upheld", "objection-rejected"] },
      { "catalog": "communications", "tags": ["closing"] },
      { "tags": ["decision"] }
    ]
  }
}
```

The field is an ordinary rich-text field. The offer is what lets its value name texts.

- **Each source has its own selectors.** `catalog` is a declared catalog alias; omit it for the
  template's own catalog. That catalog is not included implicitly.
- **`catalog: "*"`** explicitly searches the own catalog plus every dependency the template's
  catalog declares, at the versions it pins. It never searches unrelated tenant catalogs. Each
  source's keys and tags apply across that scope; a listed key may match texts in several catalogs.
  A wildcard-listed key must exist in at least one reachable catalog. Dependency content that is
  unavailable to the validator remains unknown rather than being reported as missing.
  Options and submitted blocks identify the concrete catalog alias (omitted for own), never `*`.
- **`texts`** lists explicit text keys. Each must exist, even when no data example uses it. Adding
  another key requires changing the contract.
- **`tags`** takes any text carrying at least one of them. A category may gain texts without
  changing the contract. A tag no text carries is allowed.
- **Keys and tags are additive within a source:** a listed text or a matching tag selects it.
  Neither selector means all eligible texts of that source. An explicitly empty selector is an
  error, never shorthand for all texts.
- **Sources form a union.** A text selected by several sources appears once per resolved catalog,
  text and subject. Several rules may name the same catalog; an identical repeated source is an
  error. Listing a key never bypasses data-type or language compatibility.
- `sources` has 1 to 20 entries. Each source lists at most 50 tags (1 to 50 nonblank characters)
  and 500 text keys, each once. Nulls, unknown members and the earlier `{tags, from}` shape are
  refused. `text-offer-v1.json` is the published schema for this configuration, not a field-value
  schema.
- The offer is allowed on a field of a template's own data contract only, not inside a data type
  or a stencil's parameters. Removing the extension disables standard-text selections for it.

A text is offered for the field when:

- one of its sources selects it; and
- it has no data type, **or the contract has a field of its data type** (the same catalog and key,
  whatever alias each side uses, as in ADR 0062); and
- it has content for the letter's language (rule 3).

Clients recognise the capability from the data contract and ask the text-options endpoint for
resolved choices. They do not load catalogs, implement source selection, match data types or
resolve placeholders. A client offering only ordinary rich text can still submit that where the
contract allows it. A standard-text-aware client needs the options operation in addition to the
contract; the contract does not embed an evolving library of paragraphs.

| The contract                                             | The text's `applicant.name` reads                           |
| -------------------------------------------------------- | ----------------------------------------------------------- |
| has `case` of the type                                   | `case.applicant.name`                                       |
| is based on the type (the type's fields are at its root) | `applicant.name`                                            |
| has `applicant` and `representative`, both a `person`    | the text is offered once for each; the block says which     |
| has no field of the type                                 | the text is not offered, and the template's author sees why |

There is no mapping for a template whose data has another shape. Its author gives the contract a
field of the type, and the client fills it.

### 3. The letter's language picks the wording

A text is one thing with the same meaning in every language. Each alternative has a language and
content; all share the text's key, name, tags and data type.

- An alternative **fits** when its language is the letter's language, or the letter's language
  starts with it (`nl` fits `nl-NL`). When two fit, the longer language tag wins.
- When none fits, the text **is not offered**. There is no fallback to another language.

Variants share the same source policy and permitted text identities. Their resolved language can
change the available wording; a missing alternative is visible through options, and a submitted
reference without applicable wording is refused. Attributes selecting other wording of the same
text identity, such as a brand, are a possible extension (Later), not variant-specific allowlists.

### 4. The letter names its texts

The field's value is rich text, as for any rich-text field. A standard text is a block in it,
beside the person's own paragraphs:

```jsonc
{
  "type": "doc",
  "content": [
    { "type": "standardText", "attrs": { "text": "objection-upheld" } },
    {
      "type": "standardText",
      "attrs": { "text": "hearing-held" },
      "content": [
        {
          "type": "paragraph",
          "content": [{ "type": "text", "text": "We heard you on 3 March." }],
        },
      ],
    },
    { "type": "paragraph", "content": [{ "type": "text", "text": "Your permit stays valid." }] },
  ],
}
```

| In the field                           | Meaning                           | What is printed                               |
| -------------------------------------- | --------------------------------- | --------------------------------------------- |
| a `standardText` block without content | the text as it is                 | Epistola fills it from the letter's data      |
| a `standardText` block with content    | the person's version of that text | the content, with its marked values filled in |
| any other block                        | the person's own words            | as written                                    |

**A text leaves Epistola filled in, with each value marked.** The form and a client get this for
"We heard you on {hearingDate}, {salutation}.":

```jsonc
{
  "type": "paragraph",
  "content": [
    { "type": "text", "text": "We heard you on " },
    {
      "type": "field",
      "attrs": { "id": "hearing-date", "label": "Date of hearing", "value": "3 March 2026" },
    },
    { "type": "text", "text": ", " },
    { "type": "field", "attrs": { "id": "salutation", "label": "Salutation" } }, // not resolved
    { "type": "text", "text": "." },
  ],
}
```

- A screen prints `value`. Where there is none it prints the label as a placeholder:
  "[Salutation]".
- **The person edits around the marks.** The content they send back keeps them, and Epistola
  fills each marked value again when the letter is sent in. An edited paragraph follows the data
  until then, in every client.
- **What comes in holds an `id` and nothing else that counts.** `label` and `value` are for the
  screen and are ignored. Epistola looks the id up in the text the block names. A path or an
  expression in a letter's data is refused (#1564).
- A mark is allowed only inside a `standardText` block. A person who replaces a value by their
  own words removes the mark.
- **The key stays when the person edits the text**, so Epistola still knows which text it was.
- A `standardText` block stands between the document's paragraphs and lists. It is not allowed
  inside a list or inside another standard text, and a field without an offer refuses it.
- A text of another catalog adds that catalog's alias, which one of the field's sources names:
  `"attrs": { "text": "…", "catalog": "legal" }`.
- When the contract has two fields of the text's data type, the block says which:
  `"attrs": { "text": "contact-line", "about": "representative" }`.
- **A blank is a mark that the data cannot fill.** The person replaces it by their words. A
  letter that still has one is refused.

### 5. A text is filled in when the letter is sent in

When a letter is sent in (the form is submitted, or a client asks for a document), Epistola:

1. checks that the field offers each text the letter names, and that each mark names a
   placeholder of its text;
2. fills each text that is used as it is, and each marked value of an edited one, from the
   letter's data;
3. refuses the letter when something that must be there is missing, naming the text and the
   placeholder;
4. keeps the filled rich text with the letter, and records which text each block came from and
   whether it was edited.

Printing the letter again later gives the same letter. Asking for a field's texts, and a preview
of a letter that is not finished, fill in the same way and show a placeholder for what is
missing.

| A placeholder                      | Asking for texts, preview | Letter sent in     |
| ---------------------------------- | ------------------------- | ------------------ |
| has a value                        | the value                 | the value          |
| has no value, and may be empty     | nothing                   | nothing            |
| has no value, and must have one    | its label, as placeholder | refused, naming it |
| is a blank that nobody filled      | its label, as placeholder | refused, naming it |
| names a placeholder its text lacks | its label, as placeholder | refused, naming it |

"May be empty" is what the placeholder says (`optional`). For a field picked on the text's page it
is copied from the data type when the field is picked.

## What each person sees

**The person who writes a letter**, in the form:

```
Explanation                                                        [ + Add a text ]
┌────────────────────────────────────────────────────────────────────────────┐
│ ┃ Objection upheld                                      [ Edit ] [ Remove ] │
│ ┃ We have reconsidered case BZ-2026-0142 and agree with you, Jane Jansen.   │
│                                                                            │
│ Your permit stays valid.                                                   │
└────────────────────────────────────────────────────────────────────────────┘

Add a text    [ search…          ]   [ upheld ] [ rejected ]
  Objection upheld     We have reconsidered case BZ-2026-0142 and agree …
  Hearing held         We heard you on [Date of hearing]. …     1 value missing
```

- It is one editor. A picked text is a block in it, and they type their own words above, below
  or between texts.
- They see texts with the case's values in them, never a placeholder or a key.
- **Edit** makes the text theirs. While they are in the form its values still follow the data:
  a name corrected elsewhere in the form shows in the paragraph. It is fixed when they submit.
- A missing value is marked before they pick. They fill it in elsewhere in the form, or edit the
  paragraph and type it.

**The person who writes a text**, on the text's page: a tab per language, plain writing, and a
button that inserts a field of the data type by its title, or a blank. A placeholder's settings
show its label, its format and whether the value may be missing in a letter; its expression is
under Advanced. Most never see a path or a schema. Whoever wants more than a field and a format
writes an expression and gives it a label.

**The template's author**, selecting the rich-text component on the canvas: one **Rich text**
concept, with **Allow standard texts** and a source picker. Each source row chooses the catalog,
explicit texts and/or tags. The editor writes the underlying contract field and selects the
appropriate versioned rich-text schema. Existing contracts keep their schema until deliberately
changed; authors do not choose schema version numbers. A developer writing a contract directly
uses v1 for the original format and v2 when standard-text references are needed and supported.

The contract editor exposes the same settings. Both show the texts offered now and why a selected
text cannot fit. A field used by two components shares its rules, as do the template's variants;
independent rules need independent data fields. There is no hidden canvas or variant policy.

**A developer of a client**:

- A system without a person sends rich text with one block:
  `{ "type": "standardText", "attrs": { "text": "objection-upheld" } }`.
- A client discovers the capability in `x-epistola-texts` on the shared data contract. Source
  selection is evaluated by Epistola for discovery and acceptance, not reimplemented by clients.
- A client with a screen of its own asks for the field's texts with the data it has
  (`POST /tenants/{tenantId}/documents/text-options`). The answer holds each offered text filled
  in with its values marked, its tags, what is missing, and the block to send for it. The client
  shows the text, printing each mark's value. It sends the block, with the person's version as
  its content when they changed it, marks included.
- A client that uses Epistola's form does nothing.

## What is checked

- **Saving a text:** every placeholder has a label; an expression can be read, and only a text
  with a data type has one; a pattern is given only to a date or a number; a placeholder's id is
  unique in its alternative; each alternative has a language (BCP 47) that no other alternative
  has. Whether an expression reads fields its data type has is not checked, as for a template.
- **Releasing a catalog:** the same for every text, each named in one message; offers have valid
  sources, aliases are declared, and every explicitly listed text exists even without examples.
- **Sending a letter in:** rule 5.

## Considered options

| Option                                                                     | Why not                                                                                                                                                                             |
| -------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Names defined on the contract field (the first version)                    | Every field defines every name; a new text means editing templates.                                                                                                                 |
| The text copied into the letter's data, with placeholders                  | The five problems under Context. It did keep an edited paragraph following the data in every client; see Consequences.                                                              |
| The client keeps the texts and sends rich text                             | Every client builds a library, and Epistola's own form has none.                                                                                                                    |
| Paragraphs in the template, shown by a condition                           | Works today for a few fixed paragraphs. With hundreds, every new text means editing templates.                                                                                      |
| Texts as stencils, placed by a block that the letter names                 | The same idea as this decision without a new kind of resource. Stencils are written in the template editor and have no languages.                                                   |
| The template writes the paragraph; the person may replace it               | Fits one standard paragraph per place, not picking from a library.                                                                                                                  |
| Editing the finished letter                                                | Makes Epistola a document editor.                                                                                                                                                   |
| A list of parts around the rich text (`{ "text": … }`, `{ "content": … }`) | A second format for the same field, a form made of separate boxes, and no way to put a text inside a sentence later. Its one gain is a shorter value for a system without a person. |
| A text returned filled in, without marks                                   | An edited paragraph stops following the data, and nobody can see that a blank is left.                                                                                              |
| Formats from a list only, no expressions                                   | Needed while a text travelled in data. Now only Epistola reads a text, so the limit buys nothing and rules out lists and wording that depends on a value.                           |
| A mapping between a template's data and a text's data type                 | A mapping to maintain and to check, before anyone has asked for it. It can be added on the field's offer without changing a text.                                                   |

## Scope boundaries

The template controls document structure, layout, conditions and repetition. A business choice
such as payment method is an enum in the data contract with conditional template/stencil content;
it does not ask a customer to choose a stencil key. Selecting arbitrary stencils to assemble a
letter is outside this feature: approved sections alone do not control their combinations.

Preview rendering can fill texts already named in an example. Temporary example overrides,
including choosing texts in the template editor without changing the saved example, are a
separate ticket and are not required by this change. Such a preview must reuse the options and
filling services rather than implement their rules again.

## Later

Each of these can be added without changing a text that exists.

- **A standard text inside a sentence**, as an inline form of the same block.
- **Blanks as named inputs** beside the key, so a text with a blank can be used without editing.
- **A field that takes texts as they are only**, for wording that may not be edited.
- **A mapping** for a template whose data has another shape.
- **A text about two data types at once.**
- **Alternatives per brand** or another attribute, beside language, selecting wording of the same
  text identity using the document's resolved attributes. This does not introduce per-variant
  allowed-text policies.
- **A page that shows where a text was used**, from what rule 5 records.
- **Checking that an expression reads fields its data type has**, for templates and texts alike,
  and seeing what a changed data type left behind (issue #1581).

Four things are hard to change later, so they are fixed now:

1. A text is written against a data type, never against a template.
2. A text is one item with its languages inside it.
3. The letter's data names a text by key and a placeholder by id; it never holds a path or an
   expression.
4. A field's offer is an explicit union of catalog sources, each with its own text keys and tags,
   stored once in the shared data contract and discoverable through it.

## Consequences

- **What is sent is still the field's rich text.** It names texts and placeholders where it held
  paths.
- **This reverses one point of the earlier version of this ADR:** "Standard texts are for
  people." A system can now name a text by key.
- **A text is a block of its own.** It is no longer inserted in the middle of a person's own
  sentence; a person who wants that edits the text, until the inline form exists (Later).
- **A client shows one kind of mark.** A client that drops it shows a text with holes.
- **A text that changes while a letter is being written** can lose a placeholder that the letter
  still marks. That letter is refused, naming it.
- **The contract's wire forms change**, all of them unreleased:
  - rich text gets a `standardText` block, allowed only in the value of a field with an offer;
  - `x-epistola-texts` is `{sources: [...]}`, with per-source keys and tags and no implicit own
    catalog; the earlier `{tags, from}` shape is replaced, not accepted as a second form;
  - the answer of the options call holds filled texts with marked values, and the block to send
    for each;
  - a `field` node gets `id`, `label`, `expression`, `optional` and `format`, and no `path`. In a
    letter's data it is a mark: only its `id` counts, and it is allowed only inside a
    `standardText` block.
- **In the suite:** filling moves from the renderer to where a letter is accepted; the form's
  editor shows a picked text as one block, filled in. Discovery, acceptance and reference tracking
  must all use the source rules, including explicitly listed texts that no example names.
- **Texts of an organisation's data model belong in the catalog that holds the data types**, and
  are offered from there.
- The feature stays alpha behind its toggle.

## Open questions

- **The block's name**: `standardText` is a working name. `text` is taken by rich text itself.
- **Tags are free words.** Is a list of known tags per catalog needed, so a mistyped tag is seen?
- **A text with a blank, used by a system without a person**: the system sends the text's
  content with the blank replaced. Named inputs (Later) would make that simpler.
