---
type: fix
scopes: [editor, stencils]
audience: user
issues: [1544]
title: The preview shows a stencil as soon as it is saved.
---

A new stencil, filled in place and saved with **Save Stencil**, stayed empty in the preview until
the preview was switched off and on or the page reloaded. The preview renders a stencil as it is
stored, and saving it changed nothing in the template, so the preview did not fetch again. It now
does after every stencil save.
