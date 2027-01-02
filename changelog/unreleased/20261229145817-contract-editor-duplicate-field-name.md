---
type: fix
scopes: [editor]
audience: user
issues: [1662]
title: The data contract editor refuses to give a field the name of another field beside it.
---

Renaming a field to a name already used in the same object merged the two fields into one and
removed the other's value from the examples, which Undo did not bring back. The field now keeps its
name, as it does for a name that is not valid. The same goes for the name of a
field of the data type the contract is based on.
