---
type: fix
scopes: [generation]
title: A job cancelled while it renders stays cancelled when the render then fails.
---

When a render failed after its job had been cancelled, the job was reported as failed instead of
cancelled. A failed render now leaves a cancelled job as it is, as a completed render already did.
