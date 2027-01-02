---
type: fix
scopes: [rest-api, generation]
issues: [1655]
title: A NUL character in a request's data is refused as a bad request.
---

A generation request whose `data` held a NUL character (`\u0000`), which PostgreSQL cannot store in
JSON, was answered with 500, and the logged error quoted the data up to that character. It is now
answered with 400, which says that a value contains a character that cannot be stored, and nothing
of the data is logged. The same holds for any other JSON an API or UI request stores.
