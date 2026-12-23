---
type: fix
scopes: [editor, stencils]
audience: user
issues: [1546]
title: The editor shows inside a stencil what the document will, also for a stencil in a stencil.
---

Inside a stencil the editor showed the template's data, which the stencil's content never sees
when the document is made. A stencil in a stencil bound straight to a template field showed the
name in the editor and nothing in the preview, while bound the right way, through the outer
stencil's parameter, it showed `<naam>` in the editor and the name in the preview. The editor now
offers and shows inside a stencil only its parameters and `sys` (and the template's data when the
stencil reads it), shows a binding's value as its instance gets it, and gives a placeholder's fill
the template's scope again.
