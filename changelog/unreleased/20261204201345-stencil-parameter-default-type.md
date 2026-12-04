---
type: fix
scopes: [editor, stencils]
audience: user
issues: [1545]
title: Defining stencil parameters says when a default does not fit its type.
---

A default that did not fit its parameter's type was accepted without a word. A number default
such as `twaalf` was stored as text and refused when the stencil was saved; a yes/no default such
as `ja` quietly became `false`, and `1.5` for a whole number became `1`. **Define parameters** now
names the default that does not fit, and **Save** waits until it does.
