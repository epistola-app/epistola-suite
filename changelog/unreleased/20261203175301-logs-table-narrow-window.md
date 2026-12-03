---
type: fix
scopes: [operations, ui]
audience: user
issues: [1516]
title: The Logs page stays readable in a narrow or zoomed window.
---

The message column took whatever the fixed columns left, so at 120% zoom it shrank to a letter wide
and every message ran one letter per line. The table now keeps room for the message and scrolls
sideways instead.
