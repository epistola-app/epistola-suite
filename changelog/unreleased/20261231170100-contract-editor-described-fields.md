---
type: fix
scopes: [editor]
audience: user
issues: [1666]
title: Saving a data contract no longer offers to delete example values it describes without naming.
---

For a contract that says what fields it does not name hold, with `additionalProperties` or
`patternProperties`, the values of such fields were listed as unknown and removed when the save was
confirmed. They are now left alone.
