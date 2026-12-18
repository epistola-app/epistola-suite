---
type: fix
scopes: [api, generation]
issues: [1502]
title: A preview over its render budget says why, instead of a 500.
---

A preview of a document that is too large or too slow to render answered the REST API and the
preview on an interactive form with a 500. The REST preview now answers 400 with the reason (which
limit, and what to make smaller), and the form says the document is too large to preview.
