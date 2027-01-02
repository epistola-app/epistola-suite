---
type: fix
scopes: [data-contracts, catalog]
issues: [1733, 1734, 1735, 1736, 1737, 1738, 1739, 1740, 1741, 1742]
title: A data type's changes and examples are judged in more cases.
---

A data type that is a number, a text or a list, narrowed so that it refuses values it accepted, now
counts as a breaking change; only one that is an object did. A new field that matches one of the
contract's patterns is compared with that pattern only, no longer with the rule for fields the contract
does not name.

An example another example takes its value from stays there in more cases: while a template without a
data contract takes it, and while or after a release is merged into the draft, also when the merge moves
a dependency to a release without the example. A merge that would make examples take values from each
other in a circle is refused. A template without a data contract can no longer be saved with an example
that takes a value that is not there. Saving two data types that use each other's examples at the same
moment no longer fails.
