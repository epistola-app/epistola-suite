---
type: fix
scopes: [generation]
issues: [1564]
title: Rich text supplied as data is printed as written.
---

A Rich Text Variable block evaluated `{{…}}` in the text of the value it shows, so text a client
passed on from an end user could read the document's other data. That text is now printed as
written, as an inline rich-text value already was, and an expression node in such a value, which
its schema does not allow, is left out. Template text is unchanged.
