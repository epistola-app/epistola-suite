---
type: fix
scopes: [editor]
audience: user
issues: [1731]
title: Saving a data contract no longer offers to delete example values it describes without naming.
---

For a contract that accepts fields it does not name, with `additionalProperties` or
`patternProperties`, the values of such fields were listed as unknown and removed when the save was
confirmed, or kept the contract from being saved. They are now left alone, and the example form lists
them apart from values that are not in the contract.
