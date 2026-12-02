---
type: fix
scopes: [api]
title: REST responses leave out an optional property without a value instead of writing null.
---

Responses wrote `null` for optional properties the contract types without `null`, such as a
theme's `description` or `pageSettings`, a stencil's `tags`, and a validation error's `code`. A
client generated strictly from the contract could reject those responses. Such properties are now
left out when they have no value, as the contract allows; properties the contract requires keep
their `null`, such as a draft's `version`.
