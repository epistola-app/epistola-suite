---
type: fix
scopes: [editor, stencils]
audience: user
issues: [1726, 1727, 1728, 1729]
title: Editing a stencil in one place no longer loses text when a save or a load goes wrong elsewhere.
---

A save that finishes after you went on editing the same stencil in another place leaves that place
alone. A stencil inside another that cannot be loaded keeps showing its content, and the editor says so, also when another place in the
template does not show what you saved for that reason.
The first save of a stencil you just created asks before it replaces a colleague's version. On the
canvas a parameter without a value still shows as `<name>`, but an expression that does more than
read it, such as `$exists(params.name)`, now finds none, as it does in the document.
