---
type: fix
scopes: [data-contracts, catalog]
issues: [1725]
title: A data type narrowed in a contract breaks that contract wherever it is included.
---

The number a release needs, and the contract editor's warning, missed some changes that refuse data
accepted before: a narrowed data type included under `anyOf`, `oneOf`, `not` or `patternProperties`, a
changed definition behind a `$dynamicRef` or an anchor, and a field that must now be sent in a list
while its default covers it elsewhere. They now count as breaking. No longer counted as breaking: a new
optional field whose name matches none of the contract's patterns, and **Check formats** turned on for a
contract with only `date-time` fields, which are always checked. A field with a very long list of
values no longer holds up the comparison.
