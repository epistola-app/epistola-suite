# ADR 0059: Standard texts with placeholders on a data type

- **Status:** Proposed
- **Date:** 2026-12-14 (rewritten; the version of 2026-12-11 let a text travel in the letter's data)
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

1. **A text is written against a data type.** Its placeholders are paths into that type.
2. **A template can offer a text when its data contract has a field of that type.** Nothing is
   mapped; Epistola finds the field by its type.
3. **The letter's language picks the wording.** A text is one item with content per language.
4. **The letter names its texts; Epistola fills them in.** The field stays rich text, and a
   standard text is a block in it. A text never leaves Epistola with a placeholder in it.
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

`{applicant.name}` is shorthand for a node in the text's rich text:
`{ "type": "field", "attrs": { "path": "applicant.name" } }`.

- **A placeholder's label and type come from the data type.** A text defines neither.
- **A text does not get a data type of its own.** Its author picks the one of the organisation
  that has what the text needs, and the smallest that does: a text about an `organisation` fits
  more templates than one about an `objection-case`.
- **A text without placeholders needs no data type**, and fits every field.
- A text's data type is one of its own catalog, or of a catalog its catalog declares.

**What a text may contain** is a ladder. The first version stops at step 3. Steps 4 and 5 can be
added without changing a text that exists, because a text is only ever read by Epistola.

| Step | A text may contain                         | Example                                  | When              |
| ---- | ------------------------------------------ | ---------------------------------------- | ----------------- |
| 1    | fixed words                                | "We apologise for the delay."            | first version     |
| 2    | single values, with a format               | "on 2 October 2026"                      | first version     |
| 3    | a blank for the person who writes a letter | "because of [reason]"                    | first version     |
| 4    | a list in a sentence or as bullets         | "the objection, the mandate and the map" | later             |
| 5    | wording that depends on a value            | "Mr" or "Ms"                             | later             |
| 6    | a sentence or a table per item of a list   | one line per document received           | never: a template |

**A value's format** is chosen from a list that fits its type. It is never an expression.

| Value  | Without a format                             | Formats the author can choose              |
| ------ | -------------------------------------------- | ------------------------------------------ |
| Date   | `2 October 2026`, in the letter's language   | short, with weekday, or a pattern          |
| Number | plain, with the language's decimal separator | grouped, two decimals, or a picture        |
| Text   | as it is                                     | capitals, lower case, first letter capital |
| Yes/no | "yes" or "no", in the letter's language      | none                                       |

### 2. A template offers a text when its contract has a field of that type

A field of the template's data contract says that it takes texts, and which:

```jsonc
"case": { "$ref": "epistola:dataType/objection-case" },
"explanation": {
  "$ref": "https://epistola.app/schemas/richtext-block-v2.json",
  "x-epistola-texts": { "tags": ["explanation"], "from": ["shared"] }
}
```

The field is an ordinary rich-text field. The offer is what lets its value name texts.

- **`tags`**: the field takes every text that carries one of them. Without tags it takes every
  text that fits.
- **`from`**: the catalogs whose texts are taken, by the alias the template's catalog declares
  them with, beside the template's own catalog.
- A field does not list texts by key. A text meant for one field gets a tag of its own.
- The offer is allowed on a field of a template's own data contract only, not inside a data type
  or a stencil's parameters.

A text is offered for the field when:

- it carries one of the tags; and
- it has no data type, **or the contract has a field of its data type** (the same catalog and key,
  whatever alias each side uses, as in ADR 0062); and
- it has content for the letter's language (rule 3).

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

| In the field                           | Meaning                           | What is printed                          |
| -------------------------------------- | --------------------------------- | ---------------------------------------- |
| a `standardText` block without content | the text as it is                 | Epistola fills it from the letter's data |
| a `standardText` block with content    | the person's version of that text | the content, as written                  |
| any other block                        | the person's own words            | as written                               |

- **Apart from the key of a text, the value is plain rich text.** It holds no placeholder and no
  expression, and is printed as written (#1564).
- **The key stays when the person edits the text**, so Epistola still knows which text it was.
- A `standardText` block stands between the document's paragraphs and lists. It is not allowed
  inside a list or inside another standard text, and a field without an offer refuses it.
- A text of another catalog adds that catalog's alias:
  `"attrs": { "text": "…", "catalog": "shared" }`.
- When the contract has two fields of the text's data type, the block says which:
  `"attrs": { "text": "contact-line", "about": "representative" }`.
- **A text with a blank cannot be used as it is.** The person replaces the blank, and the block
  then has content.

### 5. A text is filled in when the letter is sent in

When a letter is sent in (the form is submitted, or a client asks for a document), Epistola:

1. checks that the field offers each text the letter names;
2. fills each text that is used as it is, from the letter's data;
3. refuses the letter when a value is missing that must be there, naming the text and the value;
4. keeps the filled rich text with the letter, and records which text each block came from and
   whether it was edited.

Printing the letter again later gives the same letter. A preview of a letter that is not finished
fills in the same way and marks what is missing.

| A placeholder in a text that is used as it is | Preview          | Letter sent in     |
| --------------------------------------------- | ---------------- | ------------------ |
| has a value                                   | the value        | the value          |
| no value, and the data type lets it be absent | nothing          | nothing            |
| no value, and the data type requires it       | a visible marker | refused, naming it |

"Requires" is what the data type says of the property at that path, in its own object.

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
button that inserts a value of the data type by its title. Clicking a value shows the formats for
its type, and whether the value may be missing in a letter. They never see a path or a schema.

**The template's author**, on a field of the data contract: "takes texts", the tags, and the
catalogs. Below it, the texts the field offers now, and those that carry a tag but do not fit,
each with the reason.

**A developer of a client**:

- A system without a person sends rich text with one block:
  `{ "type": "standardText", "attrs": { "text": "objection-upheld" } }`.
- A client with a screen of its own asks for the field's texts with the data it has
  (`POST /tenants/{tenantId}/documents/text-options`). The answer holds each offered text filled
  in as plain rich text, its tags, what is missing, and the block to send for it. The client
  shows the plain text, and sends the block, with the person's version as its content when they
  changed it.
- A client that uses Epistola's form does nothing.

## What is checked

- **Saving a text:** every path exists in its data type and ends at a single value; a format fits
  the value's type; each alternative has a language (BCP 47) that no other alternative has.
- **Releasing a catalog:** the same for every text, each named in one message.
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
| A mapping between a template's data and a text's data type                 | A mapping to maintain and to check, before anyone has asked for it. It can be added on the field's offer without changing a text.                                                   |

## Later

Each of these can be added without changing a text that exists.

- **Steps 4 and 5 of the ladder**: lists, and wording that depends on a value.
- **A standard text inside a sentence**, as an inline form of the same block.
- **Blanks as named inputs** beside the key, so a text with a blank can be used without editing.
- **A field that takes texts as they are only**, for wording that may not be edited.
- **A mapping** for a template whose data has another shape.
- **A text about two data types at once.**
- **Alternatives per brand** or another attribute, beside language.
- **A page that shows where a text was used**, from what rule 5 records.
- **Seeing what a changed data type left behind** before a release refuses it (issue #1581).

Four things are hard to change later, so they are fixed now:

1. A text is written against a data type, never against a template.
2. A text is one item with its languages inside it.
3. The letter's data names a text by key; it never holds a placeholder.
4. A field's offer is tags and catalogs.

## Consequences

- **What is sent is still the field's rich text.** It names texts where it held placeholders.
- **This reverses two points of the earlier version of this ADR:**
  - "Standard texts are for people." A system can now name a text by key.
  - "A corrected name shows everywhere." An edited paragraph follows the data while the person is
    in Epistola's form, and is fixed when the letter is sent in. A client with an editor of its
    own gets an edited paragraph as it was when the person edited it.
- **A text is a block of its own.** It is no longer inserted in the middle of a person's own
  sentence; a person who wants that edits the text, until the inline form exists (Later).
- **Plain content cannot say that a blank is left.** Epistola's form checks it before submitting;
  a client with an editor of its own has to.
- **The contract's wire forms change**, all of them unreleased:
  - rich text gets a `standardText` block, allowed only in the value of a field with an offer;
  - `x-epistola-texts` is tags and catalogs;
  - the answer of the options call holds filled, plain texts, and the block to send for each;
  - a `field` node exists only in a text's own content, never in data, and gets formats for text.
- **In the suite:** filling moves from the renderer to where a letter is accepted; the form's
  editor shows a picked text as one block, filled in; the data check for placeholders, and the handling of texts
  named by key in an offer, go; texts appear in the catalog's overview.
- **Texts of an organisation's data model belong in the catalog that holds the data types**, and
  are offered from there.
- The feature stays alpha behind its toggle.

## Open questions

- **The block's name**: `standardText` is a working name. `text` is taken by rich text itself.
- **One schema or two.** A `standardText` block is valid only in a letter's data, and a `field`
  node only in a text's content. Is that `richtext-block-v2` with two rules, or a schema for each?
- **Tags are free words.** Is a list of known tags per catalog needed, so a mistyped tag is seen?
- **How a block names a text of another catalog**: a `catalog` beside the key, as a stencil
  instance does, or one string.
- **A text with a blank, used by a system without a person**: refused for now. Named inputs
  (Later) would lift that.
