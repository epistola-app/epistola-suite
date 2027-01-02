---
type: fix
scopes: [editor]
audience: user
issues: [1660]
title: The contract editor checks examples of a Draft 7 contract as the server does.
---

Draft 7 ignores the rules beside a `$ref`. The editor applied them, so an example the server accepts
could be reported as wrong, and saving was blocked. They are now ignored in the example form, in
what a save offers to convert, when generating example data and in the fields a template can use.
