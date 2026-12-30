# Standard texts

> **Status:** Alpha, behind the `standard-texts` feature toggle (off by default). The shapes below
> may change in a minor release; the CHANGELOG says so when they do. This page describes the code
> on the branch; [ADR 0059](adr/0059-standard-texts-with-roles.md) has since moved on to roles and
> references, which are not built.

A standard text is a piece of rich text a catalog keeps for reuse, such as the paragraph that
explains why an objection was rejected. A template offers texts for one of its rich-text fields. The
letter's data names a text by its key, as it is or as a person edited it, and Epistola fills it in
from the letter's data when the letter is sent in.

Four rules hold it together:

1. **A text is written against a data type.** Its placeholders are values of that type, expressions
   read against it, or blanks.
2. **A template offers texts when its data contract has a field of that type.** Nothing is mapped;
   Epistola finds the field by its type.
3. **The letter's language picks the wording.** A text is one item with wording per language.
4. **Epistola fills a text in; the data only names it.** Formatting happens on the server, so any
   expression is allowed. Data never holds a path or an expression.

## A text

A text is a catalog resource (`text`): a key, a name, a description, tags, an optional data type,
and its wording per language (`alternatives`). Each alternative has a language (BCP 47, such as `nl`
or `nl-NL`) and content, a `text-content-v1` document. All alternatives share the key, name, tags
and data type.

```json
{
  "type": "text",
  "key": "objection-upheld",
  "name": "Objection upheld",
  "tags": ["objection", "decision"],
  "dataType": { "$ref": "epistola:dataType/objection-case" },
  "alternatives": [
    { "language": "en", "content": { "type": "doc", "content": ["…"] } },
    { "language": "nl", "content": { "type": "doc", "content": ["…"] } }
  ]
}
```

In the content a placeholder is a `field` node with an `id`, unique in that content, that a letter's
data refers to it by. It is computed or blank:

```json
{ "type": "field", "attrs": { "id": "name", "expression": "applicant.name", "label": "Applicant" } }
{ "type": "field", "attrs": { "id": "received", "expression": "receivedOn", "label": "Received on", "format": {"type": "date", "pattern": "d MMMM"} } }
{ "type": "field", "attrs": { "id": "shout", "expression": "$uppercase(reference)", "label": "Reference in capitals" } }
{ "type": "field", "attrs": { "id": "reason", "label": "Reason" } }
```

- **A computed placeholder** has one JSONata `expression`, evaluated on the server against the
  matched data-type object. Picking a field inserts a simple expression and copies its label,
  optionality and formatting once. These are then explicit text settings, independent of later
  changes to the data type. Without `optional: true` an empty result is incomplete.
- **Formatting** is an object with `type` (`date`, `date-time`, `number`, `boolean`, `uppercase`,
  `lowercase` or `capitalized`). Dates and numbers accept a `pattern`. Formatting uses the letter's
  culture; without it the expression result is printed as text. There is no direct-path form.
- **A blank** has only a `label`. The person writing the letter replaces it with words.
- **A text without placeholders needs no data type**, and fits every field that offers it.
- A text's data type is one of its own catalog, or of a catalog its catalog declares.

## Offering texts

A field of type `richtext-block-v2` offers texts with `x-epistola-texts`, a list of sources
(`text-offer-v1.json` in the contract):

```json
"case": { "$ref": "epistola:dataType/objection-case" },
"explanation": {
  "$ref": "https://epistola.app/schemas/richtext-block-v2.json",
  "x-epistola-texts": {
    "sources": [
      { "tags": ["decision"] },
      { "texts": ["objection-hearing"] },
      { "catalog": "shared", "tags": ["closing"] }
    ]
  }
}
```

- **`catalog`** says where a source takes texts from: left out, the template's own catalog; an
  alias, a catalog the template's catalog declares; `*`, the own catalog and every one it declares,
  at the versions it pins. Never a catalog it does not declare.
- **`texts`** lists texts by key, and **`tags`** takes every text carrying one of them. Both may be
  given; a text either selects is taken. A source with neither takes every text of its catalogs. An
  empty list is refused.
- **The sources together** are what the field offers. The own catalog is offered only when a source
  names it, and a text two sources take is offered once.
- **A listed key must exist.** Saving a contract that lists a text that is not there is refused, a
  listed text cannot be deleted, and moving or renaming it changes the key in the source. A key in a
  `*` source is checked when the catalog is released, against each catalog it reaches.
- At most 20 sources, each with at most 50 tags and 500 keys.

Of the texts the sources take, a text is offered when:

- it has no data type, **or the contract has a field of its data type** (the same catalog and key,
  whatever alias each side uses) that the field can reach; and
- it has wording in the letter's language.

Only a template's own data contract may offer texts: in a data type or a stencil's parameters the
keyword is refused (`TEXT_OFFER_MISPLACED`).

**Which field fills a text in.** A text's values are read from the field of its data type. When the
contract has one such field, that is the one. When it has more (`applicant` and `representative`,
both a `person`), the text is offered once for each, and the block that names it says which with
`about`. A contract _based on_ the type (its fields at its root) is `about: ""`.

**In a list.** A field inside a list (`decisions[].note`) can use a field of the type in the same
list item, or one outside any list.

## The letter's language

- An alternative **fits** when its language is the letter's language, or the letter's language
  starts with it (`nl` fits `nl-NL`; case does not matter).
- When two fit, the longer tag wins (`nl-NL` over `nl`).
- When none fits, the text **is not offered**. No other language stands in.

The letter's language is the variant's, resolved as rendering resolves it: its `system.locale`
attribute, else the tenant's default ([locale](locale.md)).

## In a letter's data

The value of a field that offers texts is rich text in which a `standardText` block names a text:

```json
{
  "type": "doc",
  "content": [
    { "type": "paragraph", "content": [{ "type": "text", "text": "Our own words." }] },
    { "type": "standardText", "attrs": { "text": "objection-upheld" } },
    {
      "type": "standardText",
      "attrs": { "text": "objection-rejected", "catalog": "shared", "about": "case" },
      "content": [
        {
          "type": "paragraph",
          "content": [
            { "type": "text", "text": "We received your objection on " },
            { "type": "field", "attrs": { "id": "received", "label": "Objection received on" } },
            { "type": "text", "text": " and checked the floor area again." }
          ]
        }
      ]
    }
  ]
}
```

- **Without `content`** the block is the text as it is, in the letter's language.
- **With `content`** it is a person's version. A `field` node in it is a _mark_ for one of the text's
  placeholders by its `id`. Only the id counts; a `label` or `value` is for the screen. A blank is
  filled in by replacing its mark with words.
- `catalog` names a text of a catalog one of the field's sources names, by its alias; `about` the field that fills it in, when more than
  one could.
- A mark outside a `standardText` block is refused.

## Asking for a field's options

`POST /tenants/{tenantId}/documents/text-options` names the template, the variant or the attributes
that choose it, the field by its place in the data (`explanation`, `decisions[1].note`) and the data
known so far. It may narrow the texts by `tags` (each one carried), a `query` on the name or
description, and a `limit` (100 by default, at most 500). The answer:

```json
{
  "release": "1.4.0",
  "variant": "default",
  "language": "en",
  "total": 2,
  "texts": [
    {
      "key": "objection-rejected",
      "name": "Objection rejected",
      "tags": ["objection", "decision"],
      "about": "case",
      "content": [
        {
          "type": "paragraph",
          "content": [
            { "type": "text", "text": "We received your objection on " },
            {
              "type": "field",
              "attrs": {
                "id": "received",
                "label": "Objection received on",
                "value": "2 October 2026"
              }
            },
            { "type": "text", "text": ". We keep the assessment, because " },
            { "type": "field", "attrs": { "id": "checked", "label": "What was checked again" } }
          ]
        }
      ],
      "missing": [{ "id": "checked", "label": "What was checked again", "reason": "blank" }],
      "block": { "type": "standardText", "attrs": { "text": "objection-rejected" } }
    }
  ]
}
```

- **`content`** is the wording in the letter's language, filled in from the data sent: each
  placeholder a mark with its id, label and, when the data gives one, its value.
- **`missing`** lists what is still to fill: a value or expression the data does not give
  (`missing`), or a blank (`blank`).
- **`block`** is the `standardText` block that names the text, to put in the field's value as it is,
  or with the person's version as its `content`.
- **`total`** counts every text the field offers for these criteria; `texts` holds at most `limit`.
- The answer names the release and the variant. Generating with the same two is the client's
  responsibility. The interactive form does it by itself: a request keeps its variant and release.

## Filling in, and what is refused

When a letter is sent in — generated, in a batch, or submitted on the interactive form — Epistola
fills in each `standardText` block, and refuses the letter when it cannot:

- **`STANDARD_TEXT_INVALID`**: the block names no text, a text no source of the field takes, a
  catalog no source names, a text without wording in the letter's language, or an `about` that is no field of
  the text's data type, or is needed and missing; or a mark outside a block.
- **`STANDARD_TEXTS_UNAVAILABLE`**: the letter names a text while standard texts are off.
- **`STANDARD_TEXT_INCOMPLETE`**: a value the data does not give, unless its field is not required
  in the data type; an expression that gives nothing, unless it is `optional`; a blank left in; a
  mark for an id the text does not have.

What is stored is the letter filled in: each block replaced by its words, so the document renders
what was accepted, even after the text changes. The request records the texts it used
(`document_generation_requests.standard_texts`: field, catalog, text, `about`, and whether edited).
A block or mark that reaches drawing unfilled fails it rather than being left out.

**A preview** (the template editor, the interactive form, a release preview) fills in the same way
but refuses nothing: a missing value or a blank shows its label in brackets, such as `[Reason]`.

## What is checked when saving and releasing

- **Saving a text** refuses a language that is not a BCP 47 tag, two alternatives in one language,
  a data type that is not a data type reference, two placeholders with one id, missing labels, an
  expression on a text without a data type, malformed formatting settings, and an expression that
  cannot be parsed (`CATALOG_TEXT_*` codes).
- **Releasing a catalog** runs the same checks against the released data types, including those of
  declared catalogs, and refuses a contract whose offer is malformed (the earlier `{tags, from}`
  included), names a catalog it does not declare, lists a text by key that is not there, sits on a
  field that is not `richtext-block-v2`, or sits outside a template's own contract.
- **Moving or renaming a text** ([relocation](catalog-resource-relocation.md)) renames it in the
  data examples of every template that names it, and in the sources that list it by key; a text
  moved to another catalog joins a source of that catalog (a new one when there is none). A move cannot add a catalog to the texts a field
  takes, so a text a template's example names and that template move to another catalog together, or
  the text leaves the examples first (`text-leaves-its-template`, a blocker).

## Where it is used

| Surface               | What it offers                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| --------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| REST                  | `POST /tenants/{tenantId}/documents/text-options` for one field, as above. Selection as for generation; a key that may only generate may ask. Generation fills texts in and refuses as above.                                                                                                                                                                                                                                                                                                                          |
| Web UI: catalog       | _Standard texts_ in a catalog's side nav. The editor focuses on wording and language tabs. _Insert placeholder_ opens a searchable choice of data values and a blank, with custom expressions under _Advanced_. Clicking a placeholder opens its label, formatting and optionality beside the text; its JSONata expression is under _Advanced_. _Text settings_ holds the name, tags, description and data type. Save and its status stay visible. The list shows keys beneath names, with resource actions in _More_. |
| Web UI: data contract | The type _Rich text with standard texts_. A checkbox makes the field offer texts, from this catalog to start with. Each source is a row: its catalog (this one, one it depends on, or this one and every one it depends on), texts chosen by name, and tags chosen from those its texts carry. The texts the sources offer together are listed, with a note on one whose data type the contract has no field of. The contract's own view lists each source. Its examples show the texts they name, by key.             |
| Interactive form      | The field is edited as rich text with a toolbar: formatting, and a choice of the texts it offers, each saying how many values it still lacks. A chosen text is added after what is written, shown filled in from the data. _Edit_ makes it the person's own; _Remove_ takes it out. The texts come from `POST /forms/{id}/text-options`, at the release or draft the request was bound to, and are asked again when other data changes ([interactive generation](interactive-generation.md)).                          |
| MCP                   | `list_texts`, `get_text`, `create_text`, `update_text` (which keeps what it is not given); a contract offers texts through `update_data_contract` ([MCP](mcp.md)). MCP previews; it never generates.                                                                                                                                                                                                                                                                                                                   |

Every surface refuses or hides standard texts while the toggle is off, and a letter that names a text
is refused then.

## Trying it in the demo

The demo turns the toggle on. Its data type _Objection case_ holds a case's reference, applicant and
date received; the objection decision's `case` field is of that type. Its _Explanation_ field has two
sources in the demo catalog: the texts tagged `decision`, and _About the hearing_ by its key. That
offers _Objection upheld_ (values, and an expression), _Objection
rejected_ (a date with a format, and a blank), both in English and Dutch, and _About the hearing_, a
text without a data type or placeholders. The example _With standard texts, one edited_ names one
text edited for the case and one as it is. Generate the template interactively to pick texts on the
form.

## Still open

Left out of the alpha on purpose, until it shows how people write and pick texts:

- **Adding a text to a data example.** The contract editor's example form shows the texts an
  example names, and lets them be edited or removed, but offers none to add.
- **Previewing offered texts in the template editor.** There is no quick switch between the texts a
  field offers.
- **Editing or creating a text from a field.** A text is shared: other fields and templates may
  offer it, so an edit from one template's editor changes it for all of them.
- **Texts in a catalog's overview.** The overview's contents and the catalog browser do not list
  texts yet; they are reached through _Standard texts_ in the side nav.
- **Paging the options in the database.** The texts are narrowed by source, tags and words in SQL;
  which fit the contract and the language is decided after. Only the texts answered are filled in.
  The interactive form asks for at most 500, the API's highest `limit`, and has no search yet, so a
  field that offers more shows only the first 500 by name.
- **Setting the offer on the template's canvas.** ADR 0059 has the rich-text component on the canvas
  edit the field's sources too; for now they are set in the data contract editor only.
- **A declared catalog's text written against a data type that catalog declares in turn.** The
  contract editor cannot tell whether the contract has a field of it, so it says the contract has
  none; the options call and sending a letter in decide it correctly.

## Where the code is

- Generation: `StandardTextFilling` (`modules/generation`) fills a text in, as marks for a screen or
  as words for a document, and says what is missing; `ProseMirrorConverter` refuses an unfilled one.
- Core: `texts/` (resource type, commands, queries, `TextChecks`, `ReleaseTextCheck`, `TextStore`,
  `TextReferences`, and `StandardTexts`, which offers texts for a field and fills a letter in), and
  the calls to it in `documents/commands/` and the previews.
- Editor: `prosemirror/richTextBlockV2Schema.ts` (a letter's rich text) and
  `prosemirror/textContentSchema.ts` (a text's own), the `block-v2` and `text-content` modes of
  `EpistolaRichTextInput`, the contract editor's `richTextFields` type, `data-form/standard-texts.ts`
  and `text-editor-lib.ts`.

## Related

- [Data contracts](data-contracts.md)
- [Interactive generation](interactive-generation.md)
- [Feature toggles](feature-toggles.md)

Release compatibility treats narrowed text sources and changes to placeholder identity or required inputs as breaking. Business data outside typed rich-text fields is never interpreted as a text instruction.
