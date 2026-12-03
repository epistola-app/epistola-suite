---
type: fix
scopes: [data-contract, editor]
audience: user
issues: [1519]
title: Removing a data contract field removes its values from the examples.
---

A removed field's values stayed in the examples, where the example editor no longer showed them and
so could not remove them. They now go with the field, and undo brings them back. Undoing a field
rename now also moves the example values back to the old name; before, they stayed under the new
name, out of sight.
