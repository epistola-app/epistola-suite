---
type: fix
scopes: [editor]
audience: user
issues: [1667]
title: The examples of a data contract shown read-only can be saved whatever its schema's defaults are.
---

The contract editor also checked the defaults of a schema it only shows as JSON, reading the schema
as fields it cannot be shown as. A default that did not fit those fields, such as a number for a
field that may be a text or a number, blocked every save without anything marked.
