---
type: fix
scopes: [data-contract, editor]
audience: user
issues: [1519]
title: Removing a data contract field removes its values from the examples.
---

A removed field's values stayed in the examples, where the example editor no longer showed them and
so could not remove them. They now go with the field, and undo brings them back; undoing a rename
moves them back to the old name. Values no field describes, left from before or from an import or
the API, are listed under "Not in the contract" with a Remove button.
