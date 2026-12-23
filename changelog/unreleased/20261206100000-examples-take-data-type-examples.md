---
type: feat
scopes: [data-contracts]
issues: [838]
title: An example can take a value from a data type's example, and detach it.
---

In the example form, a field that is a data type offers that data type's examples in place of a
value of its own. A value taken from one shows which ("Utrecht · example of Address"), offers the
data type's other examples, and can be detached: its data is copied in, to be edited as the
example's own. Such a value is checked as the data it stands for, no longer listed as unknown, and
left as it is when example data is generated.
