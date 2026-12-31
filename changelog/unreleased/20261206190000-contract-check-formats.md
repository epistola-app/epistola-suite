---
type: feat
scopes: [data-contracts, catalog]
issues: [838]
title: A template says whether its data contract's formats are checked.
---

Whether data must match a field's `format` (`email`, `date`, `uuid`, …) used to depend on the
contract's JSON Schema dialect alone: draft 7 checked formats, 2020-12 did not. A template's
`checkFormats` now decides, in any dialect, for data and for a field's default value, and travels
with its catalog releases (wire v9). Only `date-time` is always checked, as before. A
template without the setting, which is every template until now, is judged exactly as before; a
contract that includes a data type always has its formats checked. The contract editor has a
"Check formats" switch for it, on for a contract started there, and checks the examples by it.
Turning format checks on for a contract that has a format counts as a breaking change for the next
release, and the contract editor warns about it; turning them off accepts more.
