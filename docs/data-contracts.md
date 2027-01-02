# Data Contracts

A data contract defines the JSON data a template accepts. It consists of:

- a JSON Schema describing the shape and validation rules;
- one or more named test data examples used while designing and previewing the template.

It is part of the template, edited in place, and versioned only with the catalog release.

A contract can include data types, reusable schemas of its catalog or of a catalog it declares; see
[Data types](#data-types).

The contract connects the complete document flow:

```text
JSON Schema + examples -> template expressions -> ready mark -> catalog release
                                                              -> API data validation -> document
```

The schema is the source of truth. Examples help authors test a template, but they do not weaken or
replace schema validation. Data supplied for preview or document generation is validated by the
backend against the contract.

## Schema requirements and dialects

A data contract must be a valid JSON Schema whose root always describes an object. A plain JSON
object, an array-shaped root, or a schema whose union can produce a non-object root is rejected.
Object roots expressed through a local `$ref`, `allOf`, or an object-only `oneOf`/`anyOf` are valid.
Property names must be expression-safe identifiers: they start with an ASCII letter or underscore
and contain only ASCII letters, digits, and underscores.

Epistola uses the dialect declared by `$schema`. Schemas created by the visual editor declare JSON
Schema Draft 7, until they include a data type (below). When `$schema` is omitted, the backend uses Draft 2020-12. This distinction matters
for keywords whose meaning changed between drafts, such as siblings of `$ref` and
`unevaluatedProperties`.

A data type, and a contract or parameter schema that includes one, is JSON Schema 2020-12 (contract
ADR 0009 part 2): a `$schema` naming another dialect there is refused
(`CATALOG_SCHEMA_DIALECT_UNSUPPORTED`), and values are checked against each `format` (`email`,
`date`, `uuid`, …), which 2020-12 otherwise treats as a note. A contract without data types keeps
the dialect it declares. The visual editor writes such a schema in
2020-12: a contract once it is based on a data type or a field becomes one, and a data type always.
It relabels a schema written in another dialect only when no keyword in it means something else in
2020-12 (the contract module's `relabelFindings`: `dependencies`, a list in `items`, constraints
beside a `$ref` in draft 7, `unevaluatedProperties` and the like). Otherwise the schema keeps its
dialect, the banner names each such keyword, and saving waits until they are rewritten; a schema
edited as JSON is never relabelled, and the banner asks for the `$schema` instead.

Whether a contract's formats are checked is the template's `checkFormats` (contract ADR 0009 part
2), stored with the template and carried by its releases: `true` checks them in any dialect,
`false` leaves them notes, draft 7 included. A field's `default` is judged the same way, when the
contract or the setting is saved. `date-time` is the exception: its values are always checked, whatever
the setting and the dialect, because rendering parses them, with or without a time zone. A template without the setting is judged as its
dialect has it, as before the setting existed: drafts 4, 6 and 7 check formats, 2019-09 and
2020-12 do not. A contract that includes a data type is checked either way. `UpdateDataContract`,
`CreateDocumentTemplate` and `ImportTemplates` take it; a release judges data with the setting it
released. Checking formats that were not checked, in a contract that had one, is a breaking change
for a release and the contract editor's warning (`FormatCheckChange`), also when moving a field into
a data type is what checks them; no longer checking them accepts more. The contract editor shows the setting as a "Check formats" switch: the stored value,
or what the dialect does when there is none (sent only once changed), on for a contract started in
the editor, and locked on, saying why, where the contract includes a data type. It checks the
examples in the browser by the same setting. A data type's page offers no switch: data types are
always checked.

The backend performs the authoritative schema and data validation. The browser-side editor
supports a deliberately smaller projection of JSON Schema so it never silently changes the
meaning of a schema it cannot represent.

## Visual schema editing

The visual editor supports object contracts composed from:

- `string`, `number`, `integer`, `boolean`, `object`, and homogeneous `array` fields;
- nested object and array fields;
- required and optional properties;
- property descriptions and titles;
- **Can be null** on text, number, integer, yes/no, date and date-time fields, written as a type
  list such as `["string", "null"]` (with `null` among the allowed values when there are any);
- `date`, `date-time`, `email`, `uri` and `uuid` string formats;
- for text fields: allowed values (`enum`, one per line), a `pattern`, and `minLength` and
  `maxLength`;
- `minimum` and `maximum` for numeric fields;
- `minItems`, `maxItems` and **Items must be unique** (`uniqueItems`) for arrays;
- **Reject fields the contract does not name** (`additionalProperties: false`) for objects;
- a `default` value for scalar fields, validated against the field's own type, format, and range;
  with allowed values it is chosen from them;
- Epistola's registered inline and block rich-text `$ref` types.

A `pattern` is checked by the server (the regular expressions of Java and of the browser differ), so
the example form shows it as a hint and leaves the check to the save. The field panel marks a
pattern the browser cannot read as a regular expression, without blocking the save. That includes
Java-only syntax such as inline flags (`(?i)`), which the server accepts but other JSON Schema
validators, which follow ECMA-262, do not. A contract whose `pattern` or `patternProperties` key does
not compile is refused with the field it is on, such as `Property "$.name" has a "pattern" that is not
a regular expression: Unclosed character class`.

Select a field to add another field in context. Container fields offer a primary child action and
a secondary sibling action; scalar fields offer a sibling action. Each action shows the complete
destination path, such as `customer › address` or `customer › recipients items`. The new field is
selected immediately with its generated name ready to replace, so nested fields can be created
without first navigating back to their parent object. Press Enter to confirm a name or Escape to
restore it. Delete, undo, and redo keep the closest remaining field selected.

Keywords the visual editor does not edit itself — `const`, `exclusiveMinimum`, `multipleOf`,
`additionalProperties` with a schema, a format the panel does not offer, custom `x-` keywords and
others — are kept on their field. So is an edited keyword whose value the panel cannot show: an
`enum` on a number field or with blank, repeated or multi-line values, `uniqueItems: false`, a
non-text `title`. The field panel lists them read-only under **Other schema keywords**, and every
save writes them back unchanged.
Changing a field's type removes the kept keywords that depend on the type and keeps the ones that
mean the same on any type (`title`, `$comment`, `deprecated`, `readOnly`, `writeOnly` and `x-`
keywords). The root keeps its own keywords the same way, `$schema` among them, so editing never
changes a schema's dialect. A `default` on an array or object field is kept but only editable
through JSON — the visual "Default value" control is scalar-only.

Only a schema the field tree cannot show requires JSON-only schema mode: type unions other than
a scalar type with `null`, multi-branch compositions, conditionals and `not`, keywords that name other fields
(`dependentRequired`, `patternProperties`, `propertyNames`), tuple arrays, arrays directly
containing arrays, unresolved or external references, a reference inside a keyword the editor only
keeps (such as `additionalProperties` with a `$ref` to a definition), fields without a type, and a
`required` name that has no field. Renaming, adding or deleting a field next to these could silently change what
they mean.

JSON-only does not mean that the contract is invalid. It means the schema is shown read-only
because editing it as fields could change its meaning. Its examples remain editable. Replace or
change such a schema through a schema import, catalog resource, or the REST API.

Regular expressions in `pattern`, `patternProperties` and `format: regex` are evaluated with a work
budget shared by every value in one validation (about ten million character reads). A pattern that
backtracks catastrophically, such as `^(a|aa){0,10000}$`, therefore fails the value as "too
expensive" instead of keeping the server busy. Ordinary patterns, even over long text, stay far below
the budget.

### Normalization

When a schema is imported through the UI, or opened after it arrived through a catalog or the REST
API, Epistola first tries to convert it losslessly to the visual subset. It can:

- inline resolvable local `$ref` values from `$defs` or `definitions`;
- flatten compatible `allOf` object compositions;
- collapse a single-member `oneOf` or `anyOf`;
- collapse a type array containing exactly one type.

If fields or constraints conflict, a reference is unresolved or recursive, a union has multiple
meaningful branches, a member restricts the fields it does not name (`additionalProperties`) while
another adds fields, a kept keyword refers to a definition, or another conversion would discard
meaning, Epistola preserves the original schema and switches to JSON-only mode. So does a rule
beside a `$ref` in Draft 7 or older, such as `maxLength`: those dialects ignore it there, and
inlining the reference would make it apply. In 2019-09 and 2020-12 it applies already, and is merged.

An opened schema is not rewritten by opening it: it stays stored as it is until the author saves a
change, which stores the normalized form. A banner says so when normalization applied.

## Support across the editors

"Supported by JSON Schema validation" and "editable in the visual schema editor" are different
capabilities:

| Schema shape                                                                    | Backend validation                    | Visual schema editor     | Examples and Autofill        | Expression field discovery  |
| ------------------------------------------------------------------------------- | ------------------------------------- | ------------------------ | ---------------------------- | --------------------------- |
| Properties and nested objects                                                   | Yes                                   | Yes                      | Yes                          | Yes                         |
| Homogeneous arrays, including object arrays                                     | Yes                                   | Yes                      | Yes                          | Yes                         |
| Arrays directly containing arrays                                               | Yes                                   | JSON-only                | Yes                          | Yes, in Code mode           |
| Local `$ref`, `$defs`, and `definitions`                                        | Yes                                   | Normalized when lossless | Yes                          | Yes                         |
| Compatible `allOf` object compositions                                          | Yes                                   | Normalized when lossless | Yes                          | Yes                         |
| Multi-branch `oneOf` and `anyOf`                                                | Yes                                   | JSON-only                | Value-aware branch selection | Fields from all branches    |
| A scalar type with `null` (`["string", "null"]`)                                | Yes                                   | Yes (**Can be null**)    | Yes, with a null toggle      | Non-null fields are exposed |
| Other type unions                                                               | Yes                                   | JSON-only                | Yes                          | Non-null fields are exposed |
| `enum` on a text field                                                          | Yes                                   | Yes                      | A choice; used by Autofill   | Scalar field is exposed     |
| Other `enum`s, and `const`                                                      | Yes                                   | Kept, not edited         | A choice; used by Autofill   | Scalar field is exposed     |
| `title`, string lengths and patterns                                            | Yes                                   | Yes                      | Checked (patterns on save)   | Yes                         |
| `uniqueItems`                                                                   | Yes                                   | Yes                      | Checked; used by Autofill    | Yes                         |
| Other constraints and custom keywords                                           | Yes                                   | Kept, not edited         | Partly checked and used      | Yes                         |
| `additionalProperties: false`                                                   | Yes                                   | Yes                      | Unknown fields reported      | Declared fields only        |
| `additionalProperties` with a schema                                            | Yes                                   | Kept, not edited         | Yes                          | Declared fields only        |
| `default` on a scalar field                                                     | Yes                                   | Yes                      | Used by Autofill             | Scalar field is exposed     |
| `default` on an array or object field                                           | Yes                                   | Kept, not edited         | Used by Autofill             | Yes                         |
| Recursive local references                                                      | When valid in the declared dialect    | JSON-only                | Recursion is bounded         | Exposed as a safe leaf      |
| Unresolved local references                                                     | Must resolve for data validation      | JSON-only                | Not expanded                 | Exposed as a safe leaf      |
| Registered Epistola rich-text references                                        | Yes                                   | Yes                      | Yes                          | Yes                         |
| Arbitrary external references                                                   | Not an Epistola-supported integration | JSON-only                | Not expanded                 | Exposed as a leaf only      |
| Conditionals, `not`, tuple validation, `patternProperties`, `dependentRequired` | Dialect-dependent                     | JSON-only                | Not fully interpreted        | Not fully interpreted       |

For a JSON-only schema, backend validation still follows its declared dialect. The table describes
what Epistola's browser tooling understands for rendering forms, generating examples, and offering
field suggestions; it is not a replacement for the JSON Schema specification.

## Test data examples

Every authored contract must contain at least one saved test data example. The last saved example
cannot be deleted until another example has been saved. This keeps previewing and template design
possible for every contract.

The example form supports the same nested projection used for field discovery: local references,
compositions, nullable unions, union branches selected from the current value, objects, object
arrays, and directly nested arrays. For constructs it cannot interpret, use a valid example
supplied through an import or API and rely on backend validation.

The form follows the contract's rules as you type: allowed values and a fixed value are a choice,
a field that may be null has a null toggle, lengths, exclusive bounds, `multipleOf`, unique items,
`minProperties`/`maxProperties` and fields an object rejects are reported on the field, and an
explicit `null` is refused where the field does not allow it (leave the field out instead), as the
server does. A required field that may be null accepts it: `required` asks only that it is there. A field's title and description show on its label.

A schema that refers to itself describes fields without end. The form shows an object of it that has
no value yet, with its fields, and asks to fill that one in before it shows the next level.

Array add actions show where the new item will be inserted. Nested numeric path segments are
written as item numbers, for example `groups › item 1 › members`, so similarly named arrays remain
distinguishable even in deeply nested examples.

Object and array properties start collapsed to keep large examples scannable. Use **Expand all** or
**Collapse all** in the example toolbar to change the complete property tree at once; individual
groups can still be opened independently.

Empty controls show placeholder hints. Placeholders are presentation only and are never included
in saved JSON. **Autofill** writes actual test values into missing or unusable fields while
preserving meaningful values already entered. It uses, in order where applicable:

- `const`, `default`, and the first `enum` value;
- formats and numeric or array constraints;
- the field name, title, and description to infer realistic fictional values;
- a numbered `Example <field name> <n>` fallback when no meaning can be inferred.

Autofill recursively completes nested objects and arrays. Unconstrained arrays normally receive
two or three distinct items, while `minItems` and `maxItems` are respected; a list whose items must
be unique gets distinct items, and stops growing when no further distinct value fits its rules. Generated values are
deterministic, so the same example remains stable between runs. Autofill is one undoable example
operation; it is intended only for test data.

Schema changes and example changes have separate undo/redo histories. Saving stores the
current schema and all examples together as the template's contract.

## Data types

A data type is a catalog resource: a named JSON Schema, with examples of its own, that contracts,
other data types and stencil parameter schemas include by reference (contract ADR 0009,
[ADR 0061](adr/0061-resolving-data-contracts.md)). A field names one with
`{ "$ref": "epistola:dataType/postal-address" }` for its own catalog, or
`epistola:dataType/{alias}/{key}` for a catalog it declares. A data type's root may be any type.

- **Resolving.** Validation, defaults, field discovery and the example checks use the contract with
  every data type it includes resolved at the catalog version being read: the own draft, or the
  release each declaration pins. A reference that does not resolve refuses the save. The number a
  release needs, and what the contract editor warns about, judges contracts, parameter schemas and
  data types as they resolve (ADR 0061 section 7): replacing fields by a data type that holds the same
  ones breaks nothing, and narrowing a data type breaks the contracts that include it. A release
  is refused when an example no longer fits the data types it is released with.
  An example something in the draft takes its value from is not removed, by a save or by a merge.
- **Size.** References are copied out where fields are listed and examples are checked, so
  definitions that each refer twice to the next double at every level. A schema or an example that
  would hold more than 20,000 values that way is refused when it is saved, released, exported or
  imported (`SchemaExpansion`). An import counts the data types of the catalogs the release uses as
  well (`ReceivedDataTypeCheck`). One an earlier version stored is still read and rendered, unless
  it includes data types: its data cannot be judged without copying them in, so it is refused.
- **Pages.** A catalog's data types have a list, which also shows its declared catalogs' data types,
  and a page each, edited in the same schema editor as contracts. A data type whose root is not an
  object is edited as one field, `value`.
- **In the editor.** The type list offers the catalog's own and its declared catalogs' data types by
  name. A field that is a data type shows its fields read-only, with a link to the data type's page,
  where they are changed. Examples are checked against those fields as you edit.
- **Based on a data type.** A contract can be based on an object data type: _Based on_ at the top
  of the fields shows the data type's fields read-only, and the contract's own fields go beside
  them. It is stored as `{ "allOf": [{ "$ref": "epistola:dataType/postal-address" }], "type":
  "object", "properties": { … } }` in 2020-12, as every schema including a data type is; the `allOf`
  is judged whole in any version, and formats are checked on both sides. Such a contract does not reject fields it does
  not name (the data type's would count), and a data type that does leaves no room for fields of
  the contract's own. The example form then offers the data type's examples as whole examples.
- **Examples.** In an example, `{ "$epistolaExample": "epistola:dataType/postal-address#amsterdam-office" }`
  stands for that data type example's data. The example form offers a data type's examples on a
  field that is one, shows a taken value by name with the others to choose from, and **Detach**
  copies the data in to edit as the example's own. Autofill leaves a taken value as it is.

- **Over REST and MCP.** The REST API manages a release's data types (`listDataTypes`,
  `createDataType`, `getDataType`, `updateDataType`, `deleteDataType`, `markDataTypeReady`,
  `listDataTypeUsage`, with `REFERENCE_VIEW` and `REFERENCE_EDIT`); MCP has the same tools but
  deleting. A usage listing names each template, stencil or data type that includes the data type,
  and marks a use `narrowed` when its reference carries keywords beside it, which a change to the
  data type must still meet. `getTemplateDataContract` (MCP `get_bundled_data_contract`) answers a
  template's contract as one self-contained schema, `application/schema+json`, each data type it
  reaches copied into `$defs`; a contract without data types comes back as stored, and a template
  without one as `{}`. A template's `checkFormats` is read and written on the template (REST) and
  with `update_data_contract` (MCP).

Not built yet: a list item of a data type gets no example offer. The demo catalog's _Simple Letter_
shows a data type in use.

## Template expressions

The template editor derives its field picker from the contract schema. It resolves local
references, compositions, nullable types, union branches, and nested arrays without modifying the
stored schema.

Builder mode offers directly selectable non-array fields. Array paths are available in Code mode
with `[]` markers, for example `subjects[].name` or `deliveryRoutes[][].city`; inside a loop, item
fields are exposed through the loop's scoped alias. Discovery is intentionally bounded to five
nested property levels, and recursive or unresolved references stop at a safe leaf.

Field suggestions are an authoring aid. Expressions can still perform JSONata logic
that is more complex than the Builder can represent.

## Default values

A field's JSON Schema `default` stands in for the field when data leaves it out. The visual editor
edits it for scalar fields through **Default value**; any other field can carry one in JSON mode.

Generating a document, previewing one, and the REST data-validation endpoint fill in defaults
before validating, so a required field with a default may be omitted by the caller. The template
editor shows the same values in its expressions while an example leaves the field out. The fallback
is deliberately narrow:

- only an absent key is filled — an explicit `null` is kept, and validated as sent;
- optional fields with a default are filled too, not only required ones;
- nested objects are filled when the data contains them, or when the object itself has a default;
- defaults inside array items, behind a `$ref`, or inside `allOf`, `oneOf`, or `anyOf` are not
  applied.

Test data examples are validated with the same fallback. A new example starts with each required
field's default filled in; optional fields are left for **Autofill**. While an example leaves a
field out, the form shows the default that will stand in — as the input's placeholder, or as a hint
under date, date-time and yes/no controls — and clearing a field that has a default leaves it out
again rather than saving an empty value.

For compatibility, a field callers may omit — optional, or required with a default — is safe to
depend on. Adding a required field with a default, or making a field with a default required, is
not a breaking change. Removing the default from a required field is.

## Breaking changes

The editor says which changes reject data that callers of the last release send. Only releases
have callers, so the contract is measured against the one in the draft's base release, the release
its number is measured against, not against what the draft saved before: a field added since the
release and changed again breaks nobody. A banner shows the changes when the editor opens and once
edits pause, and stays after a save, because the saved contract still breaks what the release
accepts until the change is undone or released. Saving asks to confirm only the changes it adds; a
break saved before was confirmed then. A draft without a base release, and a template that is not
in it, have nothing to break.

The editor keeps no rules and no baseline of its own. Its host gives it an asynchronous check,
`checkCompatibility(next)`, which answers with the changes, whether the stored schema already makes
each one (`alreadySaved`), and a label for what was measured against (`baseline`, such as
"release 2.3.0"). It may ask a server or decide in the page. The suite asks its server
(`CheckDataContractChange`, `POST …/contract/compatibility`), which measures by the same rule a
catalog release's number follows (`SchemaCompatibilityChecker`, see
[schema versioning](schema-versioning.md#breaking-change-rules-schema-level)), so the warning and the
release agree. Measuring against a base release is not tied to templates (`SchemaChangeCheck`), so a
shared data type can use the same check. A change the check cannot be certain of, such as a changed
pattern, is shown as "counted to be safe". A renamed field shows as the old name removed, which is
what it is to a caller.

## Validation

On save, Epistola checks that:

1. the schema is valid for its declared dialect and has an object-shaped root;
2. property names meet Epistola's naming rules;
3. every array's `maxItems`, when set alongside `minItems`, is not less than it;
4. every `default` is valid for the schema at its location, resolving local references against the
   whole contract (a default beside a reference that does not resolve is not checked);
5. at least one test data example exists;
6. every example validates against the schema, after defaults are filled in.

Validation errors identify the example and failing JSON paths. The normal save flow blocks invalid
examples. If **Save anyway** is offered after a validation failure, it stores the inconsistent work
for later repair (`UpdateDataContract` with `forceUpdate`, the failures returned as warnings). Real
data is validated again when previewing or generating a document.

Since 2.0 a template has one contract, with no versions of its own. A variant's ready mark covers
its template's contract, so editing the contract makes the template's variants stale until they are
marked ready again (see [ready marks](catalog-versioning.md#ready-marks)). See
[Data Contract Storage and Compatibility](schema-versioning.md) for storage, compatibility rules,
and internal architecture.

## Missing and invalid data

When data does not satisfy the contract, Epistola reports each field to supply or correct, not
one flattened message. The analysis (`AnalyzeTemplateData`, `TemplateDataAnalyzer`) is not tied to
one use; today preview is the caller, and generation still fails as before.

- **Missing fields** are the outermost absent node, so a missing `customer` object is one entry
  with its object schema, not one per leaf. Required fields are always reported. Optional fields are
  reported only when the template reads them — a path the template's expressions use starts with
  the field's path (`customer.phone`, `orders[*].note`) — because those change what the document
  shows. Each entry has a JSON Pointer `path`, `required`, and the field's `schema` with local
  `$ref`s inlined. Rich-text `$ref`s keep their canonical URL.
- **Invalid fields** are supplied values that break the contract, with the failing JSON Schema
  `keyword`, a `message`, and the `schema` at that location. An explicit `null` for a required field
  is invalid, not missing.
- There is deliberately no single schema of "what is missing": a JSON Schema cannot say a field is
  missing in one array element only (`/orders/2/price`), so it would silently leave those out. A
  client builds its form from `missingFields` instead, one input per entry, and writes each value
  back at its pointer.

The fields are listed in schema declaration order, so the same data gives the same answer. Only
optional fields that are absent leave the data valid. The template-read rule only sees paths named
directly in expressions, so an optional field reached through computed access is not reported.

On the REST API, `POST /api/tenants/{tenantId}/documents/preview` answers invalid data with a
`template-data-invalid` problem (status 400). Its `errors[]` follows the contract's validation
problem shape — one entry per field, `field` a JSON Pointer into the request body such as
`/data/customer/name` — and `missingFields` and `invalidFields` carry the full
analysis, with paths into `data`. Over MCP, `analyze_template_data` returns the same analysis
without rendering (see [MCP](mcp.md)).

A preview can also render such data and mark the faults in the PDF: see
[Marking missing, invalid and used data](generation.md#marking-missing-invalid-and-used-data-in-a-preview-alpha).

## Related documentation

- [Standard texts](standard-texts.md): the _rich text with placeholders_ type, whose placeholders name
  fields of the data, and its `x-epistola-texts` keyword offering texts by tag and key (alpha).
- [Epistola project overview](epistola.md)
- [Data Contract Storage and Compatibility](schema-versioning.md)
- [Catalog exchange format](exchange/README.md#parts--contract-versions)
- [MCP data-contract tools](mcp.md)
