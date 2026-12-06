---
type: feat
scopes: [data-contracts]
issues: [838]
title: A data contract can be based on a data type, with fields of its own beside it.
---

"Based on" at the top of a contract's fields picks an object data type: its fields show read-only,
with a link to it, and the contract's own fields go beside them. The examples are checked against
both, and can take one of the data type's examples whole. It is stored as an `allOf` in JSON Schema
Draft 7, so formats stay checked. A contract whose root is a data type reference used to open
read-only as JSON. Saving a schema change no longer asks to "fix" a value taken from a data type's
example.
