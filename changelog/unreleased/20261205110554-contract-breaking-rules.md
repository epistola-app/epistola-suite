---
type: fix
scopes: [catalog, templates]
issues: [1552]
title: A release's number counts a data contract change as breaking exactly when it rejects data the contract accepted before.
---

Releasing a catalog failed when a template's data contract had a field that may be null. That now
works. The check now compares whole schemas, measured against the JSON Schema validator itself, so
it misses no change that rejects data and no longer calls a widening breaking. Newly counted as
breaking: a field no longer accepting null, list items that must be unique, a new `multipleOf`,
`minProperties` or `maxProperties`, an object that rejects or checks fields the contract does not
name, a fixed value, a change inside a `$ref`'d definition, and a field without a type getting one.
No longer counted as breaking: allowing null as well, `integer` becoming `number`, `minimum: 1`
becoming `exclusiveMinimum: 0`, and `enum: ["red"]` becoming `const: "red"`. A change the check
cannot decide, such as a new pattern, format or `anyOf`, still counts as breaking and is marked as
uncertain. The reasons name the field and the rule in plain words, such as
`"code" must now match ^[A-Z]+$`.
