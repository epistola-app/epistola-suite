# Standard texts

> **Status:** Alpha, behind the `standard-texts` feature toggle (off by default). The shapes below
> may change in a minor release; the CHANGELOG says so when they do. This page describes what is
> built of [ADR 0059](adr/0059-standard-texts-with-roles.md): roles, the field's role bindings, and
> letters that hold values and blanks.

A standard text is a piece of rich text a catalog keeps for reuse, such as the paragraph that
explains why an objection was rejected. A template offers texts for one of its rich-text fields. A
person picks one, and its wording becomes part of the letter, as words they may change like their
own. Where the text names a value from the data, the letter keeps a `value` node, and Epistola fills
it in when the letter is sent in.

Four rules hold it together:

1. **A text names its roles: the objects it reads, each of a data type.** Its placeholders are
   values read from a role, or blanks a person writes.
2. **A template's field binds each role to where that object is in its data.** A role it leaves
   unbound turns its values into blanks.
3. **The letter's language and attributes pick the wording.** A text is one item with wording per
   language, and per other attribute where needed.
4. **Epistola fills a value in; the data only names it.** A letter's data never holds a path or an
   expression, so no code travels in it.

## A text

A text is a catalog resource (`text`): a key, a name, a description, tags, its roles, its
placeholders and its wording (`alternatives`).

```json
{
  "type": "text",
  "key": "objection-rejected",
  "name": "Objection rejected",
  "tags": ["objection", "decision"],
  "roles": {
    "case": {
      "label": "The objection case",
      "type": { "$ref": "epistola:dataType/objection-case" }
    }
  },
  "placeholders": [
    {
      "id": "received-on",
      "label": "Received on",
      "role": "case",
      "expression": "receivedOn",
      "format": { "type": "date", "pattern": "d MMMM yyyy" }
    },
    { "id": "reference", "label": "Case reference", "role": "case", "expression": "reference" },
    { "id": "checked", "label": "What was checked again" }
  ],
  "alternatives": [
    { "attributes": { "system.locale": "en" }, "content": { "type": "doc", "content": ["…"] } },
    { "attributes": { "system.locale": "nl" }, "content": { "type": "doc", "content": ["…"] } }
  ]
}
```

- **A role** is a name templates bind (lowercase letters, digits and dashes), what a person calls it,
  and a data type: one of the text's own catalog, or of a catalog its catalog declares. A text
  without values names no role.
- **A value** has a `role` and a JSONata `expression`, read from that role's object on the server.
  Picking a field on the text page writes a simple expression and copies the field's label,
  optionality and formatting once; after that they are the text's own settings. Without
  `optional: true` a value the data does not give refuses the letter; with it, an empty value
  prints nothing.
- **Formatting** is an object with `type` (`date`, `date-time`, `number`, `boolean`, `uppercase`,
  `lowercase` or `capitalized`). Dates and numbers take a `pattern`. Formatting uses the letter's
  culture; without it the result is printed as text.
- **A blank** has only a `label`: no role, no expression, no format. The person writing the letter
  writes over it.
- **The wording** is a `text-content-v1` document per alternative. Each placeholder in it is a
  `field` node that names one of the text's placeholders by `{ "id": … }`, and only that: the text
  defines each placeholder once for every wording.

## Offering texts

A field of type `richtext-block-v2` offers texts with `x-epistola-texts` (`text-offer-v1.json` in
the contract): the sources it takes texts from, and where each role is in its data.

```json
"case": { "$ref": "epistola:dataType/objection-case" },
"explanation": {
  "$ref": "https://epistola.app/schemas/richtext-block-v2.json",
  "x-epistola-texts": {
    "sources": [
      { "tags": ["decision"] },
      { "texts": ["objection-hearing"] },
      { "catalog": "shared", "tags": ["closing"] }
    ],
    "roles": { "case": "case" }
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
- **`roles`** binds a role name to a JSONata expression, read from the object that holds the field:
  `case` for a field at the root, `party` for a field in a list item beside its `party`. `$$` is the
  whole of the data, so `$$.case` reaches the case from inside a list. A role is the same role in
  every text that names it.
- At most 20 sources, each with at most 50 tags and 500 keys.

A text the sources take is offered when it has wording for the letter (below). Each of its
placeholders then has a status for the data sent:

| Status     | When                                                                                                                                             |
| ---------- | ------------------------------------------------------------------------------------------------------------------------------------------------ |
| `found`    | A value, and the data gives it. An optional value that is empty is found, as an empty string.                                                    |
| `missing`  | A value the field can read, but the data sent does not give one (yet).                                                                           |
| `unmapped` | A value the field cannot read: its role is not bound, or its expression is a plain path the bound object's data type does not have. A blank now. |
| `blank`    | A blank.                                                                                                                                         |

Only a template's own data contract may offer texts: in a data type or a stencil's parameters the
keyword is refused (`TEXT_OFFER_MISPLACED`).

## The letter's wording

The letter's language is the variant's, resolved as rendering resolves it: its `system.locale`
attribute, else the tenant's default ([locale](locale.md)). An alternative **fits** the letter when:

- its `system.locale` is the letter's language, or the letter's language starts with it (`nl` fits
  `nl-NL`; case does not matter); and
- every other attribute it names has the value the variant gives that attribute.

Of the alternatives that fit, the one naming the most attributes wins, then the longer language
(`nl-NL` over `nl`). When none fits, the text **is not offered**: no other wording stands in. Saving
refuses two alternatives that could both fit with nothing to choose between them
(`TEXT_ALTERNATIVE_AMBIGUOUS`).

## In a letter's data

The value of a field that offers texts is rich text (`richtext-block-v2`): the v1 block nodes, plus
two inline nodes a text's wording brings in.

```json
{
  "type": "doc",
  "attrs": { "texts": [{ "text": "objection-rejected" }] },
  "content": [
    {
      "type": "paragraph",
      "content": [
        { "type": "text", "text": "We received your objection on " },
        {
          "type": "value",
          "attrs": { "text": "objection-rejected", "id": "received-on", "label": "Received on" }
        },
        { "type": "text", "text": ". We keep the assessment, because " },
        { "type": "blank", "attrs": { "label": "What was checked again" } }
      ]
    }
  ]
}
```

- **A `value`** names a placeholder: the text by its key (`text`, with `catalog`, the alias of a
  declared catalog, when it is not the template's own) and the placeholder's `id`. Its `label` is for
  the screen. It may carry marks, which the filled-in value keeps. A person who wants other words
  replaces the node with them. It is filled in from the data as the document renders it: where the
  data leaves a field out, from the data contract's default.
- **A `blank`** is a place the person still has to write, shown by its label. A letter sent in with
  one is refused.
- **`attrs.texts`** says which texts the value was made from, for counting only: nothing is filled
  in or refused because of it.
- Everything else is the person's own words: once a text is in, it is ordinary rich text.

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
      "content": [
        {
          "type": "paragraph",
          "content": [
            { "type": "text", "text": "We received your objection on " },
            {
              "type": "value",
              "attrs": { "text": "objection-rejected", "id": "received-on", "label": "Received on" }
            },
            { "type": "text", "text": ". We keep the assessment, because " },
            { "type": "blank", "attrs": { "label": "What was checked again" } }
          ]
        }
      ],
      "placeholders": [
        {
          "id": "received-on",
          "label": "Received on",
          "status": "found",
          "value": "2 October 2026"
        },
        { "id": "checked", "label": "What was checked again", "status": "blank" }
      ],
      "summary": { "found": 1, "missing": 0, "blanks": 1 },
      "reference": { "text": "objection-rejected" }
    }
  ]
}
```

- **`content`** is the wording that fits the letter, as it goes into the field's value: a `value`
  node for each placeholder the field can read, a `blank` for each blank and each unmapped value.
- **`placeholders`** gives each placeholder's status and, when found, its value formatted for the
  letter, for a screen to show.
- **`summary`** counts them: `blanks` counts blanks and unmapped values, all of which a person
  writes.
- **`reference`** is what `attrs.texts` names the text by.
- **`total`** counts every text the field offers for these criteria; `texts` holds at most `limit`.
- The answer names the release and the variant. Generating with the same two is the client's
  responsibility. The interactive form does it by itself: a request keeps its variant and release.

## Filling in, and what is refused

When a letter is sent in — generated, in a batch, or submitted on the interactive form — Epistola
reads each `value` node's text at the version the template's release pins, evaluates its
placeholder's expression on the object the field's binding of its role gives, and puts the words
in, with the node's marks. It refuses the letter when it cannot:

- **`TEXT_VALUE_MISSING`** (`text-value-missing`): a value that is not optional and that the data
  does not give.
- **`TEXT_VALUE_UNKNOWN`** (`text-value-unknown`): a value of a text or placeholder that is not
  there, of a placeholder that is a blank, or whose role the field does not bind.
- **`TEXT_BLANK_UNFILLED`** (`text-blank-unfilled`): a blank left in.
- **`STANDARD_TEXTS_UNAVAILABLE`**: the letter holds a value or a blank while standard texts are off.

A value is filled in from any text the template's catalogs reach; the field's sources decide what is
offered, not what may be filled in. Only the role binding has to be there.

What is stored is the letter filled in, so the document renders what was accepted, even after the
text changes. The request records the texts its fields say they used
(`document_generation_requests.standard_texts`: field, catalog and text, from `attrs.texts`). A
`value` or `blank` that reaches drawing fails it rather than being left out.

**A preview** (the template editor, the interactive form, a release preview) fills in the same way
but refuses nothing: a missing value or a blank shows its label in brackets, such as `[Reason]`.

## What is checked when saving and releasing

- **Saving a text** refuses role names that are not ids, a role's type that is not a data type
  reference (`TEXT_ROLE_TYPE_INVALID`), two placeholders with one id, labels missing or longer than
  200 characters, an expression without a role or a role without an expression, a role the text does
  not name, a format or optionality on a blank, malformed formatting, an expression that cannot be
  parsed, a wording field naming a placeholder the text does not define, and alternatives without a
  language (`system.locale`, a BCP 47 tag), with a malformed attribute key, or that cannot be told apart
  (`TEXT_ALTERNATIVE_INVALID`, `TEXT_ALTERNATIVE_AMBIGUOUS`). The suite checks what the contract's
  wire schema checks, so a text it saves is one its export can carry.
- **Releasing a catalog** runs the same checks against the released data types, including those of
  declared catalogs, and refuses a contract whose offer is malformed, binds a role with an
  expression that cannot be parsed, names a catalog it does not declare, lists a text by key that is
  not there, sits on a field that is not `richtext-block-v2`, or sits outside a template's own
  contract.
- **Changing a released text** is breaking when it removes or retypes a role; removes a placeholder,
  changes what one means (its role, expression or kind) or makes one required; removes an
  alternative's set of attributes; or removes a tag. Adding anything is not: letter data cannot name
  a placeholder that did not exist. A catalog takes a new version of a declared catalog's text by
  updating the dependency.
- **Changing a contract's offer** is breaking when it takes fewer texts, or stops binding a role
  (letter data holding a value of that role is then refused); binding a role to other data may
  break, as the data there may not give the value. Binding a new role is not.
- **Moving or renaming a text** ([relocation](catalog-resource-relocation.md)) renames it in the
  data examples of every template that names it, and in the sources that list it by key; a text
  moved to another catalog joins a source of that catalog (a new one when there is none). A move
  cannot add a catalog to the texts a field takes, so a text a template's example names and that
  template either stay in the catalogs they are in (a rename, also across catalogs) or end up in one
  catalog; otherwise the text leaves the examples first (`text-leaves-its-template`, a blocker).

## Where it is used

| Surface               | What it offers                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| --------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| REST                  | `POST /tenants/{tenantId}/documents/text-options` for one field, as above. Selection as for generation; a key that may only generate may ask. Generation fills values in and refuses as above.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| Web UI: catalog       | _Standard texts_ in a catalog's side nav, the list naming each text's roles and languages. The text page focuses on wording and language tabs. _Insert placeholder_ groups the fields of each role's data type under the role's label, offers a blank, and has custom expressions, with the role they read, under _Advanced_. Clicking a placeholder opens its label, role, formatting and optionality beside the text; a change applies to every wording. A placeholder pasted from another text keeps its definition, under a new id when its id means something else here. _Text settings_ holds the name, tags, description and roles: a role a placeholder reads cannot be removed, and its name is fixed. |
| Web UI: data contract | The type _Rich text with standard texts_. A checkbox makes the field offer texts, from this catalog to start with. Each source is a row: its catalog (this one, one it depends on, or this one and every one it depends on), texts chosen by name, and tags chosen from those its texts carry. Each role the offered texts read gets a binding, suggested from the objects of its data type the field reaches. The texts the sources offer together are listed, with a note on one that reads a role the field does not bind.                                                                                                                                                                                   |
| Interactive form      | The field is edited as rich text with a toolbar: formatting, and a choice of the texts it offers, each saying how many places it leaves to fill in. A chosen text goes in after what is written, as words the person may change; each value shows what the data gives, or its label in brackets, and a blank its label until written over. The texts come from `POST /forms/{id}/text-options`, at the release or draft the request was bound to, and are asked again when other data changes ([interactive generation](interactive-generation.md)).                                                                                                                                                            |
| MCP                   | `list_texts`, `get_text`, `create_text`, `update_text` (which keeps what it is not given), taking roles and placeholders; a contract offers texts and binds their roles through `update_data_contract` ([MCP](mcp.md)). MCP previews; it never generates.                                                                                                                                                                                                                                                                                                                                                                                                                                                       |

Every surface refuses or hides standard texts while the toggle is off, and a letter that holds a
value or a blank is refused then; a preview of one prints each value and blank as its label.

## Trying it in the demo

The demo turns the toggle on. Its data type _Objection case_ holds a case's reference, applicant and
date received; the objection decision's `case` field is of that type. Its _Explanation_ field takes
texts from two sources in the demo catalog, the texts tagged `decision` and _About the hearing_ by
its key, and binds the role `case` to its `case` field. That offers _Objection upheld_ (values, and
an expression), _Objection rejected_ (a date with a format, and a blank), both in English and
Dutch, and _About the hearing_, a text that reads nothing. The example _With standard texts_ is an
explanation written from two of them: its blank written over, its values left for Epistola to fill
in. Generate the template interactively to pick texts on the form.

## Still open

Left out of the alpha on purpose, until it shows how people write and pick texts:

- **Adding a text to a data example.** The contract editor's example form edits an example's rich
  text, values included, but offers no text to add.
- **Previewing offered texts in the template editor.** There is no quick switch between the texts a
  field offers.
- **Editing or creating a text from a field.** A text is shared: other fields and templates may
  offer it, so an edit from one template's editor changes it for all of them.
- **Texts in a catalog's overview.** The overview's contents and the catalog browser do not list
  texts yet; they are reached through _Standard texts_ in the side nav.
- **Paging the options in the database.** The texts are narrowed by source, tags and words in SQL;
  which have wording for the letter is decided after. Only the texts answered are filled in. The
  interactive form asks for at most 500, the API's highest `limit`, and has no search yet, so a
  field that offers more shows only the first 500 by name.
- **Setting the offer on the template's canvas.** ADR 0059 has the rich-text component on the canvas
  edit the field's sources and bindings too; for now they are set in the data contract editor only.
- **Binding suggestions.** The contract editor suggests the objects of a role's data type outside a
  list, and in the field's own list item; anything else, such as an item of another list, is typed.
- **Wording picked by attributes other than the language** is built and tested, but the demo shows
  wording per language only: its objection decision has one variant, without attributes.

## Where the code is

- Generation: `StandardTextFilling` (`modules/generation`) reads a role and evaluates and formats a
  value; `ProseMirrorConverter` refuses a `value` or `blank` that reaches drawing.
- Core: `texts/` (resource type, commands, queries, `TextChecks`, `ReleaseTextCheck`, `TextStore`,
  `TextReferences`, and `StandardTexts`, which offers texts for a field and fills a letter in), and
  the calls to it in `documents/commands/` and the previews. The text shape and its checks are the
  contract's `Texts.kt`.
- Editor: `prosemirror/richTextBlockV2Schema.ts` (a letter's rich text) and
  `prosemirror/textContentSchema.ts` (a text's own), the `block-v2` and `text-content` modes of
  `EpistolaRichTextInput`, the contract editor's `richTextFields` type and its role bindings
  (`FieldConstraints.ts`, `bindingCandidatesOf`), `data-form/standard-texts.ts` and
  `text-editor-lib.ts`.

## Related

- [Data contracts](data-contracts.md)
- [Interactive generation](interactive-generation.md)
- [Feature toggles](feature-toggles.md)

Business data outside typed rich-text fields is never interpreted as a text instruction.
