---
type: fix
scopes: [catalog, templates]
issues: [1552]
title: A release's number counts every data contract rule that rejects data it accepted before.
---

Releasing a catalog failed when a template's data contract had a field that may be null. That now
works, and allowing null as well is no longer taken for a change of type. Rules that were not
counted as breaking now are: a field no longer accepting null, list items that must be unique, an
object that rejects fields the contract does not name, a new or changed format, and a fixed value.
The reasons name the field and the rule in plain words, such as `"code" must now match ^[A-Z]+$`.
