---
type: fix
scopes: [editor]
audience: user
issues: [1661]
title: Undoing an import in the data contract editor brings a read-only contract back as it was.
---

After importing a schema over a contract the visual editor can only show read-only, Undo made that
contract editable, and saving it dropped what the editor could not show. Undo now brings back the
contract as it was stored, read-only again. Ctrl+Z also undoes an import that opened read-only,
and while typing in the import dialog it undoes the typing.
