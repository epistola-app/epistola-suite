---
type: fix
scopes: [editor]
audience: user
issues: [1658]
title: The visual data contract editor keeps a maximum on a number field that has no minimum.
---

A number or integer field with only a maximum lost it on the next change to the contract, and a
maximum typed in the field panel was shown there but never saved. A maximum now stands on its own.
