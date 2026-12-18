---
type: fix
scopes: [generation]
audience: user
issues: [1564]
title: Rich text in a document's data is printed as it is sent.
---

A rich-text value shown by a Rich Text Variable block had every `{{…}}` in its text evaluated
against the rest of the data, so whoever wrote the value could read other fields into it. Its text
is now printed as sent, and a value that holds an `expression` node fails the render. In a
template, `{{…}}` written as text still shows its value, but like an expression made in the editor
it no longer takes the bold, italic or link of the text around it.
