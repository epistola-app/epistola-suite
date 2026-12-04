---
type: fix
scopes: [editor, stencils]
audience: user
issues: [1548]
title: Saving a template also saves the stencils you are editing in place.
---

Changes made while editing a stencil in place were saved only with **Save Stencil**. Saving the
template, or its autosave, stored just the reference, so a reload lost the work without a warning.
Every save of the template now also saves each stencil being edited that changed since it was last
saved. **Stop Editing** still drops what was not saved yet.
