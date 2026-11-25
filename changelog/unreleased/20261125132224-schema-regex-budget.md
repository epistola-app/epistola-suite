---
type: fix
scopes: [security, templates]
audience: user
title: Regular expressions in data contracts are evaluated with a time limit.
---

A data contract's `pattern` and `patternProperties` could hold a regular expression that kept a server
thread busy indefinitely when checked against a crafted value, which made the server unresponsive for
every tenant. Pattern checks now stop after a fixed amount of work and report the value as invalid
instead. Checking a draft schema against examples now requires permission to edit templates. See
EPIS-2026-007.
