---
type: fix
scopes: [generation]
audience: user
issues: [1564]
title: Rich text an application supplies is printed as sent, never evaluated.
---

A rich-text value supplied in the data of a document, shown by a Rich Text block, had the `{{…}}` in
its text evaluated as an expression against the rest of the document's data. Text such as
`Hi {{secret}} / {{1+1}}` came out as `Hi S3CRET / 2`, so whoever wrote the value could read any other
field of the data and compute with it. Its `{{…}}` is now printed as it was sent, in paragraphs, lists
and headings alike, and an `expression` node inside supplied rich text is left out. Text an author
writes into a template still evaluates.
