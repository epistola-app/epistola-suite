---
type: fix
scopes: [editor]
audience: user
issues: [1507]
title: Double and triple click select a word and a paragraph in a text block.
---

A click into a text block cleared the selection a moment later, which undid the word a double click
selected, the paragraph a triple click selected and a selection extended with Shift+click. A click
now only clears a selection left from before, on its way into the text.
