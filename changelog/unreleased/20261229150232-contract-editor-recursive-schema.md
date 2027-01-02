---
type: fix
scopes: [editor]
audience: user
issues: [1665]
title: A data contract whose schema refers to itself opens in the contract editor.
---

A definition with a property that refers to the same definition, such as a person with a partner who
is a person, made the example form nest without end, and the editor failed to show. The form now
shows one level more than the example has values for, and says which field to fill in for the next. Adding
such an item to a list, which did nothing, and generating example data, which could hang or give
data the schema rejects, now stop where the definition repeats too, with null for a required field that may be null.
