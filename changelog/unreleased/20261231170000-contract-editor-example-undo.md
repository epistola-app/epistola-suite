---
type: fix
scopes: [editor]
audience: user
issues: [1730]
title: Undoing a change to an example no longer takes back a renamed or removed field.
---

After a field was renamed or removed in the data contract editor, undoing an earlier change to an
example put its value back under the old name, where the example form no longer shows it. Undo now
takes back the value only, and undoing the removal of a field brings back the value the example had,
in whatever order the two are undone.
