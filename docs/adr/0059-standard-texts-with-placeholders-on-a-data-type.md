# ADR 0059: Standard texts with placeholders on a data type

> **Status:** Proposed design; the feature remains alpha behind its toggle.

- **Date:** 2026-12-29 (rewritten; the version of 2026-12-16 named a text by key in the letter's
  data and filled it in when the letter was sent in; the version of 2026-12-11 let a text travel in
  the letter's data)
- **Deciders:** Epistola team
- **Tags:** texts, catalog, data-types, variants, rich-text, generation, expressions
- **Related:** [ADR 0062](0062-stencil-parameters-from-a-data-type.md) (finding a field of the same
  data type, reused here); [`docs/data-contracts.md`](../data-contracts.md#data-types) (data
  types); [`docs/locale.md`](../locale.md) (the document's language);
  [`docs/stencils.md`](../stencils.md); contract ADR 0009 (data types); #1564 (expressions in
  supplied rich text)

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

Three versions were built on a branch, behind the `standard-texts` toggle. None was merged.

**The first** defined a text's values by name on the template's data contract, with an expression
per name per field, and listed a field's texts by key. Every field defined every name, a new text
meant editing every template, and each language was a separate text.

**The second** wrote a text against a data type, which stays. A picked text was copied into the
letter's data with its placeholders, and filled in when the letter was printed. Data from outside
held no expressions, so a placeholder could be no more than one value, and derived values had to
come from the client.

**The third** (2026-12-16) kept the text out of the letter's data. The field's value named a text
by key in a `standardText` block; Epistola filled it in when the letter was sent in, and a person's
edited version kept marks for its values. Building and reviewing it showed:

1. **Two formats for one field.** A rich-text field held paragraphs and also blocks that named
   texts, marks that named placeholders, and versions of a text. Every client, the form, the
   editor and the renderer handled each.
2. **Values were frozen when the letter was sent in.** An edited paragraph followed the data
   only inside Epistola's form; a client that showed a text printed the values of the moment it
   asked.
3. **The block was the only way to say which text was used**, so a client that sent rich text of
   its own could not say it at all.

The template's own text already has the answer to the second: an expression node, evaluated when
the document is generated. What kept it out of a letter's data was trust: data comes from outside,
and an expression in it would run with whatever it asked for.

## Decision

Five rules.

1. **A text is written against a data type.** It defines its placeholders once: an expression
   over that type, or a blank. Its wording names them by id.
2. **A template offers a text when its data contract has a field of that type.** Nothing is
   mapped; Epistola finds the field by its type. The offer is a suggestion for the picker, and it
   sets the most the field's value may hold of expressions.
3. **The letter's language and attributes pick the wording.** A text is one item with
   alternatives keyed by attributes, its language always among them.
4. **A text reaches the letter as rich text.** Epistola hands it out ready for the field: each
   placeholder that reads data an expression node over the document's data, each blank a blank
   node. From then on it is the letter's own text.
5. **Expressions in a letter's data run when it is generated, within what the field allows.**
   A field takes none, those of the texts it offers, or any (`none`, `texts`, `any`); a request may
   ask for less, never for more.

### 1. A text is written against a data type

```jsonc
// text "objection-upheld"
{
  "type": "text",
  "key": "objection-upheld",
  "name": "Objection upheld",
  "tags": ["explanation", "upheld"],
  "dataType": { "$ref": "epistola:dataType/objection-case" },
  "placeholders": [
    { "id": "case-reference", "label": "Case", "expression": "caseReference" },
    { "id": "applicant-name", "label": "Name", "expression": "applicant.name" },
    { "id": "reason", "label": "Reason" },
  ],
  "alternatives": [
    {
      "attributes": { "system.locale": "en" },
      "content": "We have reconsidered case {case-reference} and agree with you, {applicant-name}, because {reason}.",
    },
    {
      "attributes": { "system.locale": "nl" },
      "content": "Wij hebben zaak {case-reference} opnieuw beoordeeld en geven u gelijk, {applicant-name}, omdat {reason}.",
    },
  ],
}
```

`{applicant-name}` is shorthand for a node in the alternative's rich text (`text-content-v1`):
`{ "type": "field", "attrs": { "id": "applicant-name" } }`. The wording names a placeholder; the
text says once what it is, so every alternative and every use of it reads the same value.

| Placeholder                     | In `placeholders`                                                             |
| ------------------------------- | ----------------------------------------------------------------------------- |
| an expression over the type     | `{ "id": "applicant-name", "label": "Name", "expression": "applicant.name" }` |
| a blank for the letter's writer | `{ "id": "reason", "label": "Reason" }`                                       |

- **Every placeholder has an `id`**, once in its text, and a **label**, which the text's author
  gives. An expression may also have a `format` and say that it may be empty (`optional`); a blank
  has neither.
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

**An expression** is the expression language of a template, read against the field of the text's
data type. A single field is the expression `applicant.name`; a list or wording that depends on a
value is a longer one.

- Most authors never write one. The text's page offers the data type's fields by their title.
  Picking one makes a placeholder with its path as the expression, its title as the label,
  whether the data type requires it as `optional`, and a format that fits its type. These are
  copied once: a title changed in the data type later does not change the text. Writing an
  expression is the advanced choice.
- Saving checks that an expression can be read, not that it reads fields its data type has, as
  for a template's expressions. Removing or renaming a field of a data type is a breaking change
  of that data type, so it needs a new major release.

**A format** says how the result is printed. Without one it is printed as text.

| Format                                  | Prints                                                       |
| --------------------------------------- | ------------------------------------------------------------ |
| `date`, `date-time`                     | `2 October 2026`, in the letter's language, or by a pattern  |
| `number`                                | with the language's decimal separator, or by a picture       |
| `boolean`                               | "yes" or "no", in the letter's language                      |
| `uppercase`, `lowercase`, `capitalized` | the text in capitals, in lower case, or with a first capital |

### 2. A template offers a text when its contract has a field of that type

A field of the template's data contract says which texts it offers, and how many expressions its
value may hold. The contract is the one configuration, shared by every variant; the canvas and the
contract editor edit that same configuration.

```jsonc
"case": { "$ref": "epistola:dataType/objection-case" },
"explanation": {
  "$ref": "https://epistola.app/schemas/richtext-block-v2.json",
  "x-epistola-texts": {
    "sources": [
      { "catalog": "legal", "texts": ["objection-upheld", "objection-rejected"] },
      { "catalog": "communications", "tags": ["closing"] },
      { "tags": ["decision"] }
    ],
    "expressions": "texts"
  }
}
```

The field is an ordinary rich-text field. **The offer is a suggestion**: it is what the picker
shows. A value may hold a text the field does not offer, or no text at all; the field is rich text,
and a person may write what they want there.

- **Each source has its own selectors.** `catalog` is a declared catalog alias; omit it for the
  template's own catalog. That catalog is not included implicitly.
- **`catalog: "*"`** searches the own catalog plus every dependency the template's catalog
  declares, at the versions it pins. It never searches unrelated tenant catalogs.
- **`texts`** lists explicit text keys. Each must exist, even when no data example uses it.
- **`tags`** takes any text carrying at least one of them. A category may gain texts without
  changing the contract. A tag no text carries is allowed.
- **Keys and tags are additive within a source**; neither selector means all eligible texts of
  that source. An explicitly empty selector is an error, never shorthand for all texts.
- **Sources form a union**, deduplicated by resolved catalog, text and subject. An identical
  repeated source is an error. Listing a key never bypasses data-type or language compatibility.
- `sources` has 1 to 20 entries. Each source lists at most 50 tags and 500 text keys, each once.
  `text-offer-v1.json` is the published schema.
- The offer sits on a property of a template's own data contract that `properties` and `items`
  reach: not in a data type, a stencil's parameters, or inside `allOf`, `oneOf` or `$defs`.
- **`expressions`** is the field's mode (rule 5). Left out, it is `texts` on a `richtext-block-v2`
  field. A `richtext-block-v1` field may offer texts too: it holds no expressions, so its texts
  arrive with their values as words.

A text is offered for the field when one of its sources selects it; it has no data type, **or the
contract has a field of its data type** (the same catalog and key, whatever alias each side uses,
as in ADR 0062); and it has an alternative for the letter's language and attributes (rule 3).

| The contract                                             | The text's `applicant.name` reads                           |
| -------------------------------------------------------- | ----------------------------------------------------------- |
| has `case` of the type                                   | `case.applicant.name`                                       |
| is based on the type (the type's fields are at its root) | `applicant.name`                                            |
| has `applicant` and `representative`, both a `person`    | the text is offered once for each                           |
| has the field inside a list, `decisions[]`               | `decisions[1].case.applicant.name` for the second decision  |
| has no field of the type                                 | the text is not offered, and the template's author sees why |

There is no mapping for a template whose data has another shape. Its author gives the contract a
field of the type, and the client fills it.

### 3. The letter's language and attributes pick the wording

A text is one thing with the same meaning in every language and for every brand. Each alternative
has `attributes` and `content`; all share the text's key, name, tags, data type and placeholders.

```jsonc
"alternatives": [
  { "attributes": { "system.locale": "nl" }, "content": … },
  { "attributes": { "system.locale": "nl", "letters.brand": "acme" }, "content": … },
  { "attributes": { "system.locale": "en" }, "content": … }
]
```

- Attributes are keyed as a variant's are: `system.locale`, or `<alias>.<key>` for another
  catalog's attribute, which the catalog declares. **`system.locale` is required.**
- An alternative **fits** a letter when the letter has every attribute it names with that value.
  Its language fits when it is the letter's language or a prefix of it (`nl` fits `nl-NL`); the
  system's locale list has only region tags. Other attributes match exactly.
- Of the alternatives that fit, the one that names **the most attributes** wins, then the one
  with the longer language.
- Two alternatives one letter could both get as well are refused when the text is saved: the same
  attributes, or as many attributes, none of them contradicting the other's.
- When none fits, the text **is not offered**. There is no fallback to another language.

The letter's attributes are those of its variant. Variants share the same source policy; their
attributes choose the wording, not which texts are allowed.

### 4. A text reaches the letter as rich text

A field that offers texts is a `richtext-block-v2` field: `richtext-block-v1` plus three things.

| Added                       | What it is                                                                                        |
| --------------------------- | ------------------------------------------------------------------------------------------------- |
| an `expression` inline node | JSONata, evaluated against the document's data when it is generated; a `label` for a screen       |
| a `blank` inline node       | a place a person still has to fill in, shown by its `label`; a value with one is refused          |
| `attrs.texts` on the doc    | the texts the value was based on, `{ "text": …, "catalog": … }`: for counting only, never refused |

Text is printed as written in v2: `{{…}}` in a text node is never evaluated. Only expression nodes
are. (v1 evaluates `{{…}}` in supplied text today, #1564; that stays until it is fixed.)

The form and a client ask Epistola for a field's texts (`getTextOptions`). Each comes back ready:

```jsonc
// "We heard you on {hearing-date}, {salutation}, because {reason}." in decisions[1].note
[
  {
    "type": "paragraph",
    "content": [
      { "type": "text", "text": "We heard you on " },
      {
        "type": "expression",
        "attrs": {
          "expression": "$formatDate(decisions[1].case.hearing.date, 'd MMMM yyyy')",
          "label": "Date of hearing",
        },
      },
      { "type": "text", "text": ", " },
      {
        "type": "expression",
        "attrs": { "expression": "decisions[1].case.salutation", "label": "Salutation" },
      },
      { "type": "text", "text": ", because " },
      { "type": "blank", "attrs": { "label": "Reason" } },
      { "type": "text", "text": "." },
    ],
  },
]
```

- **Each placeholder's expression is rebased** to the field's place in the data, and its format
  becomes part of the expression. Its label goes with it, so a screen shows "Date of hearing" or
  the value, never JSONata.
- **The letter prints the data it is generated with.** A value that changes between picking the
  text and generating the letter is the new value, in every client.
- **A blank is a blank node.** The person replaces it by their words. A value that still holds
  one is refused when the document is generated.
- **With `none`** each placeholder that reads data is its value as words, and a value the data
  sent leaves out is a blank. In a `richtext-block-v1` field, which has no blank node, it is its
  label between square brackets, which nothing refuses.
- **The person edits freely.** It is one rich-text value; the text is theirs once picked.
- Each option names its `reference`, which a client puts in the value's `attrs.texts`.

| What the data sent to `getTextOptions` has  | In the content (`texts`) | `missing` |
| ------------------------------------------- | ------------------------ | --------- |
| a value                                     | the expression node      | —         |
| no value, and the placeholder may be empty  | the expression node      | —         |
| no value, and the placeholder must have one | the expression node      | `missing` |
| a blank                                     | a blank node             | `blank`   |

`missing` warns the person before they pick: the expression is evaluated again when the letter is
generated, so data that arrives later fills it.

### 5. Expressions in a letter's data run within what the field allows

This changes the trust principle of the earlier versions, which kept every expression out of a
letter's data. Data comes from outside; an expression in it is still only one that Epistola allows.

| Mode    | A value of the field may hold                                                                  |
| ------- | ---------------------------------------------------------------------------------------------- |
| `none`  | no expression                                                                                  |
| `texts` | only expressions that the texts the field offers produce, rebased to that field: exact matches |
| `any`   | any expression that can be read, within the limits                                             |

- **The field's mode is the ceiling.** A generation request (`generateDocument`, each batch item,
  a preview, `getTextOptions`) may send `expressions` to lower it for every field, never to raise
  it. A `getTextOptions` request that asks for more than its field allows, and a value that holds
  more than its field then allows, are refused with `text-expressions-not-allowed`, naming the
  place.
- **`texts` is the default** for a field with an offer; a `richtext-block-v2` field without one
  takes `none`. `texts` lets a person edit around a text's values, and keep or delete them, but not
  write an expression of their own.
- **`any` exists in the contract, and Epistola refuses it** until expressions from data have a
  memory budget of their own.
- **Limits for every expression from data:** it can be read; a value holds at most a fixed number
  of expression nodes; `$eval` is not available; the template's expression timeout and depth
  bounds apply.
- **In Epistola's form** every expression must come from a text, whatever the mode.

## What each person sees

**The person who writes a letter**, in the form:

```
Explanation                                                        [ + Add a text ]
┌────────────────────────────────────────────────────────────────────────────┐
│ We have reconsidered case BZ-2026-0142 and agree with you, Jane Jansen,    │
│ because [Reason].                                                          │
│                                                                            │
│ Your permit stays valid.                                                   │
└────────────────────────────────────────────────────────────────────────────┘

Add a text    [ search…          ]   [ upheld ] [ rejected ]
  Objection upheld     We have reconsidered case BZ-2026-0142 and agree …
  Hearing held         We heard you on [Date of hearing]. …     1 value missing
```

- It is one editor. A picked text is inserted where the cursor is, and they type their own words
  around it.
- They see the case's values, never JSONata or a key. A value shows as a chip with its label on
  hover; a blank shows its label to type over.
- A missing value is marked before they pick. They fill it in elsewhere in the form.

**The person who writes a text**, on the text's page: the text's placeholders once, a tab per
language or attribute set, plain writing, and a button that inserts a placeholder, a field of the
data type by its title, or a blank. A placeholder's settings show its label, its format and whether
the value may be missing; its expression is under Advanced.

**The template's author**, selecting the rich-text component on the canvas: one **Rich text**
concept, with **Allow standard texts**, a source picker and the expression mode. The editor writes
the contract field and its rich-text schema. The contract editor exposes the same settings. Both
show the texts offered now and why a selected text cannot fit.

**A developer of a client**:

- A system without a person sends rich text. It may copy a text's content from `getTextOptions`.
- A client with a screen of its own asks for the field's texts with the data it has. It shows each
  text, printing each expression node's label or value and each blank's label, and puts the
  content in the field's value, with the person's changes, and the `reference` in `attrs.texts`.
- A client that uses Epistola's form does nothing.

## What is checked

- **Saving a text:** each placeholder defined once, with a label; an expression can be read, and
  only a text with a data type has one; a pattern only for a date or a number; each placeholder its
  wording names defined; each alternative has a BCP 47 `system.locale`, well-formed attributes,
  and no other alternative that a letter could get as well.
- **Releasing a catalog:** the same for every text; offers have valid sources and a known mode,
  aliases are declared, every explicitly listed text exists, and a data example holds no
  expression its field does not allow and no blank.
- **Generating a letter:** each rich-text value against its field's mode and the request's, the
  limits, and no blank left (rule 5).

## Considered options

| Option                                                      | Why not                                                                                                                      |
| ----------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------- |
| Names defined on the contract field (the first version)     | Every field defines every name; a new text means editing templates.                                                          |
| The text copied into the letter's data, with placeholders   | Placeholders could be single values only; derived values came from the client.                                               |
| A `standardText` block named by key, filled in when sent in | The third version: two formats for one field, values frozen when sent in, and no way for plain rich text to say its text.    |
| A text returned filled in, values as words                  | The letter prints the values of the moment the text was picked. Kept as mode `none`, for a field or a request that wants it. |
| Expressions in data written as `{{…}}` in text              | Cannot be told apart from a person's words, and cannot carry a label. v2 has a node for it.                                  |
| One mode per field in a request                             | One request-wide value that lowers each field is enough; a request that needs more per field can be added later.             |
| The client keeps the texts and sends rich text              | Every client builds a library, and Epistola's own form has none.                                                             |
| Paragraphs in the template, shown by a condition            | Works for a few fixed paragraphs. With hundreds, every new text means editing templates.                                     |
| Texts as stencils, placed by a block that the letter names  | Stencils are written in the template editor, have no languages, and a letter's data would choose its structure.              |
| A mapping between a template's data and a text's data type  | A mapping to maintain and to check, before anyone has asked for it. It can be added on the offer without changing a text.    |

## Scope boundaries

The template controls document structure, layout, conditions and repetition. A business choice
such as payment method is an enum in the data contract with conditional template/stencil content;
it does not ask a customer to choose a stencil key. Selecting arbitrary stencils to assemble a
letter is outside this feature.

Previews of a template fill texts named in an example as the letter would. Choosing texts in the
template editor without changing the saved example is a separate ticket.

## Later

Each of these can be added without changing a text that exists.

- **Mode `any` in Epistola**, once expressions from data have a memory budget.
- **A field that takes texts as they are only**, for wording that may not be edited.
- **A mapping** for a template whose data has another shape.
- **A text about two data types at once.**
- **A page that shows where a text was used**, from `attrs.texts`.
- **Checking that an expression reads fields its data type has**, for templates and texts alike,
  and seeing what a changed data type left behind (issue #1581).
- **`{{…}}` no longer evaluated in supplied `richtext-block-v1` text** (#1564).

Four things are hard to change later, so they are fixed now:

1. A text is written against a data type, never against a template.
2. A text is one item with its alternatives inside it, keyed by attributes with its language
   always among them.
3. The letter's data holds rich text. An expression in it is an expression node of
   `richtext-block-v2`, and runs only as far as the field's mode and the request allow.
4. A field's offer is an explicit union of catalog sources, each with its own text keys and tags,
   with its expression mode, stored once in the shared data contract and discoverable through it.

## Consequences

- **A field's value is plain rich text again**, with two more inline nodes. There is no second
  format to handle, and a text once picked is the letter's own.
- **This reverses a point of the earlier versions**: a letter's data may now hold expressions,
  within the field's mode. A field takes none unless its contract says so.
- **Which text a letter used is what its client says**, in `attrs.texts`. A client that does not
  say it cannot be counted; nothing depends on it.
- **A text that changes after a letter is written** does not change that letter: the letter has
  its own copy of the wording and the expressions.
- **The contract's wire forms change**, all of them unreleased: `richtext-block-v2` is v1 plus
  expression and blank nodes and `attrs.texts`; a text has `placeholders` and alternatives by
  `attributes`; `x-epistola-texts` has `expressions`; the options answer holds ready rich text and
  a `reference`; generation requests take `expressions`.
- **In the suite:** filling moves out of acceptance into `getTextOptions`; generation evaluates
  expression nodes in v2 values within the mode, and refuses blanks; the form inserts a text where
  the cursor is.
- **Texts of an organisation's data model belong in the catalog that holds the data types**, and
  are offered from there.
- The feature stays alpha behind its toggle.

## Open questions

- **Tags are free words.** Is a list of known tags per catalog needed, so a mistyped tag is seen?
- **The cap on expression nodes per value**: a number to choose when it is built.
