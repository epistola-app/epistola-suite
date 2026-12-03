---
type: fix
scopes: [editor]
audience: user
issues: [1522]
title: A list made from several selected lines gets one item per line.
---

Lines ended with Shift+Enter, or pasted from Word, are lines of one paragraph, so choosing a bulleted
or numbered list made them a single item. Each selected line now becomes an item of its own; lines
outside the selection stay as they were.
