---
type: fix
scopes: [editor, theme-editor, data-contract]
audience: user
issues: [1499]
title: An editor opens again when its content holds the text <!--.
---

A template, theme or data contract with `<!--` anywhere in it, such as in a text block, a name or
an example value, could not be opened in its editor by anyone: the page wrote the editor's data in
a form the browser refused to read. The page now writes `<`, `>` and `&` in a way that reads back
as the same text and still cannot break out of the page's script element.
