---
type: fix
scopes: [editor, stencils]
audience: user
issues: [1637]
title: Editing a stencil in place no longer loses the text of another stencil in the template.
---

Starting or stopping to edit a stencil emptied the stencils placed in its placeholders, and saving
it did the same around its other instances. If one of those was being edited, saving it then stored
it empty for every template that uses it. What is in a placeholder now stays as it is, also when a
stencil cannot be loaded, and the editor says so when another stencil has to be finished first.
