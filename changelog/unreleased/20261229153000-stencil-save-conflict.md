---
type: fix
scopes: [editor, stencils]
audience: user
issues: [1642]
title: Saving a stencil in the editor asks before it replaces a colleague's version.
---

The editor asks before a stencil you edit in place replaces a version someone else saved meanwhile.
It forgot to when the stencil was read again while you were editing, which selecting another place it
is used in was enough for. Two saves that overlapped, by you and the autosave, asked about a save by
someone else that never happened. The question now comes only, and always, when someone else saved.
