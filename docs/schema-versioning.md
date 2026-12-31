# Data Contract Storage and Compatibility

## Overview

A template's data contract (the JSON Schema defining what data a template accepts, plus its test
data examples) is part of the template, edited in place. Since 2.0 there are no contract versions:
the catalog release is the only version (contract ADR 0002), and a release carries each template's
contract with the rest of its content.

For the author-facing workflow, visual editor support, examples, Autofill, and known limitations,
see [Data Contracts](data-contracts.md). This page describes how the contract is stored and checked.

## Package Structure

```
templates/
  contracts/
    commands/UpdateDataContract.kt     # Replace schema and/or examples
    queries/GetDataContract.kt         # The template's contract
    SchemaCompatibilityChecker.kt      # Schema structural diff
    SchemaPathNavigator.kt             # JSON Schema tree navigation
  commands/UpdateDataExample.kt, DeleteDataExample.kt
  analysis/
    TemplatePathExtractor.kt           # Extracts data paths from expressions
```

## Storage

- The template's content (`resource.dataModel`, [ADR 0038](adr/0038-catalogs-in-2-0.md)) — the JSON
  Schema, absent when the template has none.
- `resource.dataExamples` — the examples, each with a key; at least one is required.

The data paths a variant's model reads are not stored: `TemplatePathExtractor` computes them from
the model when they are needed (the 1.x `template_variants.referenced_paths` column was dropped by
the 2.0 migration chain).

`UpdateDataContract` validates the schema and property names, requires an example, and validates
every example against the schema; with `forceUpdate` the failures come back as warnings instead.

A variant's [ready mark](catalog-versioning.md#ready-marks) covers its template's data contract, so
editing the contract makes every variant of the template stale, and the catalog cannot be released
until they are marked ready again.

The 2.0 upgrade gave each template its draft contract, else its latest published one. The old
`contract_versions` table stays as history nobody reads.

## Compatibility Checking

1. **Schema structural diff** (`SchemaCompatibilityChecker`): compares two schemas for field
   removal, type changes, required changes and constraint narrowing.
2. **Template field usage** (`TemplatePathExtractor`): extracts which data paths a template's
   expressions reference, computed from the model.

`ChangeKindEvaluator` uses `SchemaCompatibilityChecker` alone to compare a draft with its base
release. The contract editor keeps no rules of its own: its host gives it an asynchronous check of
the schema a save would store. The suite's check measures it against the contract in the same base
release, with the same checker, through the query `CheckDataContractChange` and the UI route
`POST …/contract/compatibility`, so the warning and the release agree. 1.x also cross-referenced a variant's paths against the old and
new schema when a contract version was published; 2.0 has no contract versions, so that check was
removed.

### Breaking change rules (schema level)

A change is breaking when some data the old schema accepts, defaults filled in as generation fills
them, is refused by the new one. Two policies add to that: removing a field is breaking although no
data is refused (the template no longer reads it), and naming a new optional field is not, although
data could hold it before with any value (a field the contract did not name was never promised,
unless the contract said what such fields may hold).

| Change                                                                       | Breaking?          |
| ---------------------------------------------------------------------------- | ------------------ |
| Add optional field                                                           | No                 |
| Remove field                                                                 | **Yes**            |
| Change field type (`integer` → `number` accepts more, so it is not)          | **Yes**            |
| Allow `null` as well (`"string"` → `["string", "null"]`)                     | No                 |
| No longer allow `null`                                                       | **Yes**            |
| Make optional field required, or drop the `default` of a required one        | **Yes**            |
| Add new required field without a `default`                                   | **Yes**            |
| Narrow constraints (enum, const, bounds, `multipleOf`, lengths, counts)      | **Yes**            |
| Require unique items (`uniqueItems: true`)                                   | **Yes**            |
| Reject or check fields the contract does not name (`additionalProperties`)   | **Yes**            |
| Add or change a `pattern` or `format`                                        | **Yes**, uncertain |
| Add or change a keyword the check does not compare (`anyOf`, `if`, `not`, …) | **Yes**, uncertain |
| Widen constraints                                                            | No                 |
| Change description or title                                                  | No                 |

How it compares:

- **Kinds of value.** A type is read as a list of types, so a field typed `["string", "null"]` has
  the type `string` when it is there. A rule for one kind of value narrows only a field that took
  that kind: a new `minimum` on a text field changes nothing.
- **Few values.** A field with an `enum`, a `const`, or the type `boolean` or `null` has each value
  judged against the new rules, so `enum: ["red"]` → `const: "red"` breaks nothing.
- **Bounds as bounds.** `minimum: 1` → `exclusiveMinimum: 0` widens; on an integer field the bounds
  compare as whole numbers. A new `multipleOf` breaks unless the old step was a multiple of it.
- **Field counts.** A new `maxProperties` or `minProperties` compares with what the old object could
  hold: its fields when it took no others, its required fields.
- **References.** Local `$ref`s are followed, so a change in a definition shows where it is used; a
  definition, recursive or not, is compared once with the same counterpart. An `allOf` whose parts do not conflict is compared as one
  schema. A keyword the check does not compare counts as changed when a definition it refers to did,
  directly or through another. One taken away counts only where it kept values from a rule that is
  still there, such as `patternProperties` beside `additionalProperties`.
- **Defaults.** A `default` excuses a missing field only where generation fills it in: along
  `properties`, not inside list items, fields the contract does not name, or a `$ref`.
- **The data as a whole** is always an object, so only the object an old root schema accepted counts.

A change marked uncertain counts as breaking to be safe, and says so (`certain: false`; the editor
adds "counted to be safe"): a pattern may accept what the old one did, and whether a `format` refuses
anything depends on the contract's declared version. Draft 7 and earlier check formats (the visual
editor declares Draft 7); 2019-09, 2020-12 and a contract without `$schema` treat them as labels,
except `date-time`, which the suite always checks. The check does not read `$schema` yet, so it
counts a format change as breaking either way. A rule the check cannot judge in an old schema, such
as an `anyOf`, makes every change within it uncertain too. A schema that takes more steps than the
check allows ("too complex to compare"), or that it fails on, counts as one uncertain breaking
change, so it never keeps a catalog from being released.

`SchemaCompatibilityOracleTest` holds all of this to the JSON Schema validator itself: every pair
of some 110 field schemas, in six places in a contract, against a set of values. Its schemas declare
no `$schema`, so it measures the 2020-12 rules; Draft 7 differs in formats and in a `$ref` ignoring
the keywords beside it, which it does not measure yet. Data the old schema
accepts and the new one refuses must be reported, and a change reported as certain must refuse some
of that data.

### Template-level incompatibility

| Situation                                | Incompatible for this template? |
| ---------------------------------------- | ------------------------------- |
| Removed field that template uses         | **Yes**                         |
| Changed type of field that template uses | **Yes**                         |
| Removed field that template does NOT use | No                              |
| Field made required                      | No (template provides it)       |
| Constraint narrowed                      | No (doesn't affect rendering)   |

## Referenced Paths Extraction

`TemplatePathExtractor` walks the template's node/slot graph and extracts all data contract paths
from expressions.

### Expression sources

- Loop/datalist/datatable: `node.props["expression"]` with `itemAlias` scoping
- Conditional: `node.props["condition"]`
- QR code: `node.props["value"]`
- Text content: inline ProseMirror expression nodes

### Loop alias resolution

Inside a loop on `orders` with `itemAlias: "order"`, the expression `order.name` resolves to the root path `orders[*].name`. Nested loops compound: `orders[*].items[*].price`.

### Output format

`TemplatePathExtractor` returns the paths as a set:

```json
["customer.name", "orders", "orders[*].total", "orders[*].items[*].price"]
```

`Set<String>` in Kotlin, empty when the model reads no data.
