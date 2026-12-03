---
type: fix
scopes: [data-contract]
audience: user
issues: [1517]
title: The read-only data contract shows each field's type as the editor names it.
---

The read-only view of a data contract showed the raw schema type, so a date field read "string",
and a nested field's name was not indented but sat in a wider grey box. Each field now shows the
type the contract editor gives it, such as Date, Yes/No or List of Text, and nested names are
indented under their parent.
