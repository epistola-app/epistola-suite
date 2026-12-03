---
type: fix
scopes: [editor]
audience: user
issues: [1508]
title: Ctrl+Z and Ctrl+Shift+Z work while typing in a text block.
---

Undo did nothing until you left the text block, and then undid whole blocks. It now steps back
through what you typed, then on to earlier changes in the template. An undo right after typing no
longer lets the undone text come back on save.
