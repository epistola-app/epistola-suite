---
type: fix
scopes: [templates]
issues: [1552, 1664]
title: A data contract whose fields may be null can be saved and viewed.
---

JSON Schema writes a field that may be null with a list of types, such as `"type": ["string", "null"]`.
A contract with such a field could not be saved, through the editor, the REST API or MCP, and its
data contract tab failed to list its fields; checking the examples against a new schema failed too.
Such a field now counts as the type it has when it is there. The contract editor also accepts null
in an example for such a field when it is required, which it reported as missing, and no longer
asks to migrate the examples that already fit it.
