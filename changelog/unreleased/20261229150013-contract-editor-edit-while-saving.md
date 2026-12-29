---
type: fix
scopes: [editor]
audience: user
issues: [1663]
title: Changes made in the data contract editor while it is saving are no longer taken for saved.
---

A field or example changed between pressing Save and the server's answer was marked as saved
without having been sent, and was gone after a reload. Such a change now stays unsaved, can still be
undone, and goes along with the next save.
