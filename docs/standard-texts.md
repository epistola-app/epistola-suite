# Standard texts

> **Status:** Alpha, behind the `standard-texts` feature toggle (off by default). The shapes below
> may change in a minor release; the CHANGELOG says so when they do. The design is ADR 0059.

A standard text is a piece of rich text a catalog keeps for reuse, such as the paragraph that
explains why an objection was rejected. A template offers it for one of its rich-text fields. Whoever
prepares the document picks one, edits it for the case, and sends it as that field's data. Rendering
fills in its placeholders from the document's data.

Three rules hold it together:

1. **A text is written against a data type.** Its placeholders are paths into that type.
2. **A template offers a text when its data contract has a field of that type.** Nothing is mapped;
   Epistola finds the field by its type.
3. **The letter's language picks the wording.** A text is one item with wording per language.

## A text

A text is a catalog resource (`text`): a key, a name, a description, tags, an optional data type,
and its wording per language (`alternatives`). Each alternative has a language (BCP 47, such as `nl`
or `nl-NL`) and content, a `richtext-block-v2` document. All alternatives share the key, name, tags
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

In the content a placeholder is a node naming a path into the data type:

```json
{ "type": "field", "attrs": { "path": "applicant.name" } }
```

- **A placeholder's label and type come from the data type**: its field's `title` and `format`.
- **A value is formatted by its type and the letter's language**: a `date` prints as
  `2 October 2026` in an English letter and `2 oktober 2026` in a Dutch one. A placeholder may carry
  a pattern of its own (`"format": "d MMMM"`), with the patterns `$formatDate` and
  `$formatLocaleNumber` take.
- **A blank is a placeholder without a path**: `{ "type": "field", "attrs": { "label": "Reason" } }`.
  The person preparing the document replaces it with words.
- **A text without placeholders needs no data type**, and fits every field that offers it.
- A text's data type is one of its own catalog, or of a catalog its catalog declares. A placeholder
  names a simple field of it (a string, number, integer or boolean, not inside a list).

A placeholder node may also carry `label` and `value`. Editors use them for display; rendering
ignores them.

## Offering texts

A rich-text field says which texts it offers, by tag and by key:

```json
"case": { "$ref": "epistola:dataType/objection-case" },
"explanation": {
  "$ref": "https://epistola.app/schemas/richtext-block-v2.json",
  "x-epistola-texts": { "tags": ["decision"], "texts": ["objection-hearing"] }
}
```

A text of the template's catalog is offered for the field when:

- it is named in `texts` or carries one of `tags`; and
- it has no data type, **or the contract has a field of its data type** (the same catalog and key,
  whatever alias each side uses); and
- it has wording in the letter's language.

**When a text is picked**, the path of the field of its data type is put before each placeholder's
path: `applicant.name` becomes `case.applicant.name`. From then on a placeholder is a path into the
document's own data, and that is what the client sends back.

| The contract                                             | A placeholder `applicant.name` becomes  |
| -------------------------------------------------------- | --------------------------------------- |
| has `case` of the type                                   | `case.applicant.name`                   |
| is based on the type (the type's fields are at its root) | `applicant.name`                        |
| has `applicant` and `representative`, both a `person`    | the text is offered once for each field |

**In a list.** A text field inside a list (`decisions[].note`) can use a field of the type in the
same list item (`decisions[].case`, "the item this field is in"), or one outside any list. A field of
the type inside another list is not used.

## The letter's language

- An alternative **fits** when its language is the letter's language, or the letter's language
  starts with it (`nl` fits `nl-NL`; case does not matter).
- When two fit, the longer tag wins (`nl-NL` over `nl`).
- When none fits, the text **is not offered**. No other language stands in.

The letter's language is the variant's, resolved as rendering resolves it: its `system.locale`
attribute, else the tenant's default ([locale](locale.md)).

## Asking for a field's options

`POST /tenants/{tenantId}/documents/text-options` names the template, the variant or the attributes
that choose it, the field by its place in the data (`explanation`, `decisions[1].note`) and the data
known so far. The answer:

```json
{
  "release": "1.4.0",
  "variant": "default",
  "language": "en",
  "placeholders": [
    { "path": "case.applicant.name", "label": "Full name", "value": "Jane Jansen" },
    { "path": "case.receivedOn", "label": "Objection received on", "value": "2 October 2026" }
  ],
  "texts": [
    {
      "key": "objection-upheld",
      "name": "Objection upheld",
      "tags": ["objection", "decision"],
      "field": "case",
      "content": { "type": "doc", "content": ["…"] }
    }
  ]
}
```

- **`placeholders`** is what the person may insert: the simple fields of the contract the field can
  reach, each with its value for the data sent, when it has one.
- **`texts`** holds the fitting wording of each offered text, its paths already those of the
  document's data, each placeholder carrying its label and value for display. `field` is the field
  of the data type the text was put under; absent for a text without a data type. A text offered
  for two fields appears twice.
- The answer names the release and the variant. Generating with the same two is the client's
  responsibility. The interactive form does it by itself: a request keeps its variant and release.

The client sends the edited rich text as the field's data.

## Rendering and missing values

When a document renders, each placeholder is replaced by the value at its path, formatted by its
field's type and the letter's language. Inside a list, `[]` is the item the rich text is in.

- **A final document** is refused when a placeholder has no value or a blank is left: the job fails,
  naming the label. The interactive form refuses the submit instead and shows at the field what is
  still to replace, so a person never meets the failed job.
- **A preview** (the template editor, the interactive form, a release preview) shows the label in
  brackets instead, such as `[Reason]`, so the person sees what is still to fill in.

## What is checked

- **Saving a text** refuses a language that is not a BCP 47 tag, two alternatives in one language,
  a data type that is not a data type reference, a placeholder naming no simple field of the data
  type, and a placeholder with a path on a text without a data type (`CATALOG_TEXT_*` codes).
- **Releasing a catalog** runs the same checks against the released data types, including those of
  declared catalogs, and refuses a contract whose offer of texts is malformed or sits on a field that
  is not `richtext-block-v2`.
- **Validating data**, for generation and previews, refuses a placeholder whose path is not a simple
  field of the contract the rich-text field can reach (keyword `placeholder`).
- **Moving or renaming a text** ([relocation](catalog-resource-relocation.md)) renames it in the
  offer of every template that names it by key. A template offers only texts of its own catalog, so
  a text and a template naming it move to another catalog together or not at all
  (`text-leaves-its-template`, a blocker). A text reached only by a tag moves freely. A text that
  moves away from its data type names it through the catalog it is in.

## Where it is used

| Surface               | What it offers                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| --------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| REST                  | `POST /tenants/{tenantId}/documents/text-options` for one field, as above. Selection as for generation; a key that may only generate may ask.                                                                                                                                                                                                                                                                                                                                                                 |
| Web UI: catalog       | _Standard texts_ in a catalog's side nav. The create dialog asks a name, a key and the first language, chosen from the installation's languages with the tenant's document language first. A text's page is its wording, with a formatting toolbar and a tab per language (a choice adds one, a button removes the one shown); beside it the data type, whose fields are chips that a click puts where the cursor is, a blank to insert by saying what goes there, and the text's name, tags and description. |
| Web UI: data contract | The type _Rich text with placeholders_. What the field offers is chosen from the catalog's tags and texts, and the texts it then offers are listed, with a note on one whose data type the contract has no field of. The read-only view shows the tags and keys. Its examples hold placeholders; the example form offers the fields to insert, and the canvas shows a placeholder as a chip.                                                                                                                  |
| Interactive form      | The field is edited as rich text with a toolbar: formatting, a choice of the texts it offers, and a choice of the values it may name. A chosen text is put where the cursor is, beside what is already written. Both choices come from `POST /forms/{id}/text-options`, at the release or draft the request was bound to ([interactive generation](interactive-generation.md)).                                                                                                                               |
| MCP                   | `list_texts`, `get_text`, `create_text`, `update_text` (which keeps what it is not given); a contract offers texts through `update_data_contract` ([MCP](mcp.md)).                                                                                                                                                                                                                                                                                                                                            |

Every surface refuses or hides standard texts while the toggle is off. Only rendering does not check
it: a document whose data holds rich text with placeholders renders the same either way.

## Trying it in the demo

The demo turns the toggle on. Its data type _Objection case_ holds a case's reference, applicant and
date received; the objection decision's `case` field is of that type. Its optional _Explanation_
field offers the texts tagged `decision`, written on the data type in English and Dutch (the rejected
one has a blank), and _About the hearing_ by key, a text without a data type or placeholders. The
example _With a standard text, edited_ renders an edited text. Generate the template interactively
to pick a text on the form.

## Still open

Left out of the alpha on purpose, until it shows how people write and pick texts:

- **Previewing offered texts in the template editor.** Today an example can hold a text as the
  field's value, and the canvas and PDF preview show it with the example's values. There is no
  quick switch between the texts a field offers.
- **Editing or creating a text from a field.** Today a text is edited on its own page. A text is
  shared: other fields and templates may offer it, so an edit from one template's editor changes it
  for all of them.
- **Texts in a catalog's overview.** The overview's contents and the catalog browser do not list
  texts yet; they are reached through _Standard texts_ in the side nav.

## Where the code is

- Generation: `RichTextFields` (`modules/generation`) fills placeholders in, formats values and
  refuses or marks missing ones.
- Core: `texts/` (resource type, commands, queries, `TextChecks`, `ReleaseTextCheck`, `TextOffer`,
  `TextOptionsReader`, `ListTextDataTypes`), the data check in
  `templates/validation/RichTextPlaceholders.kt`, and `documents/queries/GetFormTextOptions.kt`.
- Editor: `prosemirror/richTextBlockV2Schema.ts`, the `block-v2` mode of `EpistolaRichTextInput`,
  `schema-editor/schema/placeholder-fields.ts`, the contract editor's `richTextFields` type,
  `data-form/standard-texts.ts` and `text-editor-lib.ts`.

## Related

- [Data contracts](data-contracts.md)
- [Interactive generation](interactive-generation.md)
- [Feature toggles](feature-toggles.md)
