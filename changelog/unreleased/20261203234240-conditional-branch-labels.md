---
type: fix
scopes: [editor]
audience: user
issues: [1511]
title: An if/else block keeps showing which branch is which.
---

Once both branches of a conditional held blocks, the editor no longer showed which one appears when
the condition holds and which otherwise. Each branch is now labelled on the canvas, with "If" and
the condition (or "If not" for an inverse one) above the first and "Else" above the second, whether
it is empty or filled.
