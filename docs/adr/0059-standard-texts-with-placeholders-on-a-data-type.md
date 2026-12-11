# ADR 0059: Standard texts with placeholders on a data type

- **Status:** Proposed
- **Date:** 2026-12-11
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

A first version was built on a branch, behind the `standard-texts` toggle, and never merged. In it, a text is a
catalog resource whose placeholders name values (`applicant`). The template's data contract
defines every name with an expression, on the field (`x-epistola-values`), and lists the texts the
field offers by key (`x-epistola-texts`). Each language of a text is a text of its own.

Building it showed four problems:

1. **Template logic sits in the data contract.** The contract describes data; the expressions are
   how the template prints it.
2. **Every field defines every name.** A field that offers eighty texts defines all their names,
   and nothing makes two authors use the same name for the same thing.
3. **A field lists its texts by key.** A new text means editing every template that should offer
   it.
4. **A language is a separate text.** Nothing ties a text to its translation, and the number of
   texts multiplies by every language.

What is settled, and stays:

- Standard texts are for people. A system that knows what to say sends rich text.
- A picked text is inserted where the person wants it and stays editable. What is sent is the
  field's rich text, nothing else.
- Options are always asked for a field of a template. Epistola is not a general content system.
- Texts are catalog resources and part of a release.
- A catalog may hold hundreds of texts, a tenant thousands.
- Placeholders are filled when the letter renders, as the rest of the letter is. A corrected name
  then shows everywhere, not everywhere but the paragraph.
- A text holds no expressions, conditions or loops, and neither does the rich text a client sends
  (#1564).

An earlier version of this ADR added a mapping between the template's data and a text's data
type, written as expressions per field. It is left out: see "Considered options" and "Later".

## Decision

Three rules.

1. **A text is written against a data type.** Its placeholders are paths into that type.
2. **A template can offer a text when its data contract has a field of that type.** Nothing is
   mapped; Epistola finds the field by its type.
3. **The letter's language picks the wording.** A text is one item with content per language.

### 1. A text is written against a data type

```jsonc
// data type "objection-case"
{
  "type": "object",
  "properties": {
    "applicant": {
      "type": "object",
      "properties": { "name": { "type": "string", "title": "Applicant" } },
      "required": ["name"],
    },
    "caseReference": { "type": "string", "title": "Case reference" },
    "decisionDate": { "type": "string", "format": "date", "title": "Date of decision" },
    "hearingDate": { "type": "string", "format": "date", "title": "Date of hearing" },
  },
  "required": ["applicant", "caseReference", "decisionDate"],
}
```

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

`{applicant.name}` is shorthand here. In the rich text it is a node:
`{ "type": "field", "attrs": { "path": "applicant.name" } }`.

- **A placeholder's label and type come from the data type**: `title` and `format`. A text defines
  neither.
- **A value is formatted by its type and the letter's language**: a `date` prints as
  `2 October 2026` in an English letter and `2 oktober 2026` in a Dutch one. A placeholder may
  carry a pattern of its own (`"format": "d MMMM"`), with the patterns `$formatDate` and
  `$formatLocaleNumber` take.
- **A blank is a placeholder without a path**:
  `{ "type": "field", "attrs": { "label": "Reason" } }`. The person replaces it with words.
- **A text without placeholders needs no data type**, and fits every field.
- A text's data type is one of its own catalog, or of a catalog its catalog declares.

### 2. A template offers a text when its contract has a field of that type

A rich-text field says which texts it offers, by tag and by key, in the template's data contract:

```jsonc
"case": { "$ref": "epistola:dataType/objection-case" },
"explanation": {
  "$ref": "https://epistola.app/schemas/richtext-block-v2.json",
  "x-epistola-texts": { "tags": ["explanation"], "texts": ["closing-remark"] }
}
```

`x-epistola-values` goes. The offer is the only thing the contract says about texts, and it is a
fact about the field, not an expression.

A text is offered for the field when:

- it is named in `texts` or carries one of `tags`; and
- it has no data type, **or the contract has a field of its data type** (the same catalog and
  key, whatever alias each side uses, as in ADR 0062); and
- it has content for the letter's language (rule 3).

**When the text is picked**, the field's path is put before each placeholder's path.
`{applicant.name}` becomes `{case.applicant.name}`. From then on a placeholder is a path into the
document's own data, and that is what the client sends back.

Three cases of where the field is:

| The contract                                             | A placeholder `applicant.name` becomes  |
| -------------------------------------------------------- | --------------------------------------- |
| has `case` of the type                                   | `case.applicant.name`                   |
| is based on the type (the type's fields are at its root) | `applicant.name`                        |
| has `applicant` and `representative`, both a `person`    | the text is offered once for each field |

**In a list.** A text field inside a list (`decisions[].note`) can use a field of the type in the
same list item (`decisions[].case`, written with `[]`: "the item this field is in"), or one
outside any list. A field of the type inside another list is not used.

### 3. The letter's language picks the wording

A text is one thing with the same meaning in every language. Each alternative has a language and
content; all share the text's key, name, tags and data type.

- An alternative **fits** when its language is the letter's language, or the letter's language
  starts with it (`nl` fits `nl-NL`).
- When two fit, the longer language tag wins (`nl-NL` over `nl`).
- When none fits, the text **is not offered**. There is no fallback to another language.

The letter's language is the variant's, resolved as rendering resolves it
([`docs/locale.md`](../locale.md)).

### Asking for a field's options

`POST /tenants/{tenantId}/documents/text-options` names the template, the variant or the
attributes that choose it, the field and the data known so far. The answer:

```jsonc
{
  "release": "1.4.0",
  "variant": "english",
  "language": "en",
  "placeholders": [
    { "path": "case.applicant.name", "label": "Applicant", "value": "Jane Jansen" },
    { "path": "case.hearingDate", "label": "Date of hearing" },
  ],
  "texts": [
    {
      "key": "objection-upheld",
      "name": "Objection upheld",
      "tags": ["explanation", "upheld"],
      "content": {},
    },
  ],
}
```

- **`placeholders`** is what the person may insert: the simple fields of the contract that the
  field can reach (rule 2, "In a list"), each with the value it has now when known.
- **`texts`** holds the fitting alternative of each offered text, its paths already those of the
  document's data. Each placeholder in the content carries its label and its value when known,
  for display. A text offered once per field says which field.
- The answer names the release and the variant. Generating with the same two is the client's
  responsibility. The interactive form does it by itself: a request keeps its variant and version.

The client sends the edited rich text as the field's data. The label and value on a placeholder
are ignored.

### Rendering and missing values

Rendering replaces each placeholder by the value at its path in the document's data.

| Placeholder                           | Preview          | Final document |
| ------------------------------------- | ---------------- | -------------- |
| has a value                           | the value        | the value      |
| a path that is not required, no value | nothing          | nothing        |
| a required path, no value             | a visible marker | refused        |
| a blank                               | a visible marker | refused        |

"Required" is what the contract says of the property at that path.

### What is checked

- **Saving a text:** every path exists in its data type and ends at a simple value; each
  alternative has a language (BCP 47) that no other alternative of the text has.
- **Releasing a catalog:** the same, and a text named by key in an offer exists. A text named by
  key cannot be deleted while a template offers it; a text reached only by a tag can.
- **Validating data:** a placeholder whose path is not a simple field of the contract that the
  field can reach is refused.
- **Generating:** the table above.

## Cases

**A. The template uses the same data type.** Its contract has `case`, an `objection-case`. Every
text tagged `explanation` that is written against `objection-case` is offered, with no mapping.

**B. The person edits a text.** They pick _Objection upheld_, add a sentence and send:

> We have reconsidered case `{case.caseReference}` and agree with you, `{case.applicant.name}`.
> Your permit stays valid.

The letter prints "We have reconsidered case BZ-2026-0142 and agree with you, Jane Jansen. Your
permit stays valid." If the name is corrected before generating, the letter shows the new name.
To fix a value, the person replaces the placeholder with typed words.

**C. A general text in the same field.** "Questions? Call `{phone}`." is written against
`organisation`. The contract also has `sender`, an `organisation`. The text is offered beside the
objection texts, as "Questions? Call `{sender.phone}`."

**D. The template's data has another shape.** Its data holds `person.firstName` and
`zaak.nummer`, and no `objection-case`. No text written against `objection-case` is offered. The
author adds a field of that type to the contract, and the client fills it.

**E. An English letter, a text only in Dutch.** The text is not offered for that letter.

**F. A value that is not there.** The text "We heard you on `{case.hearingDate}`. `{Reason}`",
where `Reason` is a blank and the hearing date is not required:

| Situation                              | Preview                              | Final document           |
| -------------------------------------- | ------------------------------------ | ------------------------ |
| the blank is still there               | "We heard you on . [Reason]"         | refused: a blank is left |
| the blank replaced, no hearing date    | "We heard you on . There was no…"    | generated, date empty    |
| the blank replaced, hearing date known | "We heard you on 3 November 2026. …" | the same                 |
| `{case.applicant.name}` without a name | "[Applicant]"                        | refused: required        |

**G. A new text.** Someone adds _Objection partly upheld_, tagged `explanation`. After the
catalog's next release every field offering that tag offers it. No template changes.

**H. Narrowing.** Texts carry `upheld` or `rejected` beside `explanation`. The answer gives each
text's tags, and the person or the client filters on them.

## Tested against imagined texts

No customer texts were at hand, so twelve were imagined from the situations this feature is for.

| #   | Text                                                           | Result                                                                  |
| --- | -------------------------------------------------------------- | ----------------------------------------------------------------------- |
| 1   | "We have reconsidered case `{caseReference}` …"                | fits                                                                    |
| 2   | "You can appeal until `{appealDeadline}`."                     | fits when the client sends the deadline; the template cannot compute it |
| 3   | "Dear `{applicant.salutation}`," ("Mr Jansen", "heer Jansen")  | fits only when the client sends the words in the letter's language      |
| 4   | "We still need: `{missingDocuments}`."                         | does not fit: no lists. The person types the list                       |
| 5   | "The building is a listed monument, so the permit is refused." | fits: one text per reason, with a tag                                   |
| 6   | "You are invited on `{start}` at `{start}`."                   | fits with a pattern per placeholder                                     |
| 7   | "Your `{document.kind}` is ready."                             | as 3                                                                    |
| 8   | "You will receive € `{refund.amount}`."                        | fits with a number pattern                                              |
| 9   | "We apologise for the delay."                                  | fits; no data type                                                      |
| 10  | "Artikel 7:11 Awb bepaalt …", Dutch only                       | fits; not offered for an English letter                                 |
| 11  | "Questions? Call `{phone}`.", in every letter                  | fits when the contract has a field of `organisation` (case C)           |
| 12  | "Kind regards, team Permits", different per brand              | does not fit yet: alternatives per brand come later                     |

## Considered options

| Option                                                                  | Why not                                                                                                                                       |
| ----------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------- |
| Names defined on the contract field (the first version)                 | The four problems under Context.                                                                                                              |
| A mapping per field or per template, as expressions (this ADR, earlier) | A Texts tab, a mapping to maintain and expressions to check, before anyone has asked for them. It can be added later without changing a text. |
| Filled in when the text is picked, then plain rich text                 | The paragraph keeps old values while the rest of the letter follows the data.                                                                 |
| Paths the text's author writes into one template's data                 | A text then fits one template.                                                                                                                |
| Parameters per text, bound per text (as a stencil instance)             | A binding per text per field. With hundreds of texts nobody maintains that.                                                                   |
| Values supplied by the client beside the text                           | A second input beside the data contract, for values that are already in the data.                                                             |
| Texts as stencils                                                       | A stencil holds layout and expressions and is placed by the template's author. A text is edited per document and comes back as data.          |

## Later

Each of these can be added without changing a text that exists.

- **Values the template computes** (an appeal deadline, a full name), as named fields beside the
  data.
- **A mapping** for a template whose data has another shape.
- **A text about two data types at once.**
- **Alternatives per brand** or another attribute, beside language, with the most specific one
  that fits winning.
- **Offering what exists only in another language**, apart, for a person who translates by hand.
- **Lists:** a placeholder on a list of simple values, printed as "A, B and C" or as bullets.
- **A text placed fixed** by the template's author, in a block, with no person involved.
- **Counting use**, from the keys of inserted texts carried on the document.
- **Texts of another catalog**, offered by alias, as data types are.
- **Seeing what a changed data type left behind**: the texts whose placeholders name a field that
  is gone. Today a release refuses them, naming each; a list of them beforehand is issue #1581.

Three things are hard to change later, so they are fixed now:

1. A text is written against a data type, never against a template.
2. A text is one item with its languages inside it.
3. In the data, a placeholder is a path and never an expression.

## Consequences

- **The contract's wire forms change**, all of them unreleased:
  - the `field` node gets `path` in place of `name`, and an optional `format`;
  - a text gets `dataType` and `alternatives`, which replace its single language, attributes and
    content;
  - `x-epistola-texts` becomes tags and keys; `x-epistola-values` goes.
- **In the suite:** the values panel of the contract editor goes; a text's page gets its data type
  and a tab per language; the options call, the form picker, rendering, the checks, the MCP tools
  and the demo catalog follow.
- **Derived values come from the client** until the template can compute them: a deadline, a full
  name, a salutation in the letter's language.
- **A template must have the shared data type in its contract** to offer the texts written
  against it.
- The feature stays alpha behind its toggle.

## Open questions

- **The schema's name.** `richtext-block-v2` suggests it replaces `v1`, while both stay. A name
  such as `richtext-fields-v1` says what it is.
- **A placeholder can name any simple field the client sent.** For a client that is its own data.
  Answered while building, for the interactive form: it shows every field of the contract, and a
  placeholder may only name a field of the contract, so a placeholder reveals nothing the form
  does not show. Data a caller sends beyond the contract survives the form unchanged, but it
  travels in the page and no placeholder can name it.
- **Tags are free words.** Is a list of known tags per catalog needed?
