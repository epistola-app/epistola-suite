---
type: fix
scopes: [themes, editor]
audience: user
issues: [1672]
title: A theme change made while a save is running is saved too.
---

A change made in the theme editor before the running save was answered was shown as saved but never sent, and was gone after a reload. It is now saved next. A save that takes long is also no longer followed by a second one at the same time, which could report that someone else had changed the theme. When that save fails, the change is saved by itself as well.
