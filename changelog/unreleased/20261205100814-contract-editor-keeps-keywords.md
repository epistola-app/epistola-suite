---
type: fix
scopes: [editor]
audience: user
issues: [1552]
title: Saving a change in the visual data contract editor no longer drops parts of the schema.
---

Any edit in the visual editor rewrites the whole schema, and some parts it accepted were lost on
that save: a typed map (`additionalProperties` with a schema), the keywords next to a rich-text
field, the `format` of list items, a list that did not say what its items are, and the declared
`$schema` dialect, which was replaced by Draft 7. These are now written back unchanged.
