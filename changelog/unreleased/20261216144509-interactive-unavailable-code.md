---
type: fix
scopes: [rest-api, generation]
audience: dev
title: A generation request refused because no form can be served says so in its code.
---

When a request needs a person to complete its data but the installation has no public address for
forms, or interactive generation is off for the tenant, the 400 it is refused with now carries the
code `interactive-generation-unavailable` on `interactive.trigger`. A caller can tell it apart from
any other problem with the field and fall back on purpose, by dropping `interactive` or routing the
case to a person another way.
