---
type: fix
scopes: [editor, stencils]
audience: user
issues: [1719, 1720, 1721, 1722, 1723]
title: Undo and editing in place agree about what a stencil holds.
---

Undoing the rename or removal of a placeholder now also brings back the text the template wrote in
it at the stencil's other places, and undo reaches your changes to that text also while it is gone. A stencil you were editing is still saved when you undo its
removal. Undo after **Stop Editing** leaves the locked stencil as it was saved, instead of changing
it on the canvas only, and goes on to your last change to the template. A place that could not show
a saved stencil because another was being edited in it shows it once that is done or detached, and so
does one you removed when you undo that. **Define
parameters** no longer names a parameter twice when a data type requires it too.
