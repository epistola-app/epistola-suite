---
type: fix
scopes: [security, code-lists]
audience: user
title: A code list's stored credential is only sent to the host it was given for.
---

Updating a code list through the REST API without a credential kept the stored one, even when the
update pointed the list at a different host, so the next refresh sent the secret there. The stored
credential now follows the source only on the same origin; moving the source elsewhere requires the
credential to be given again. See EPIS-2026-010.
