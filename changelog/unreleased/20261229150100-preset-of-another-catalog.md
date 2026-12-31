---
type: fix
scopes: [themes, catalog]
audience: user
issues: [1669]
title: A new preset in one catalog no longer blocks saving in the catalogs that depend on it.
---

As soon as a catalog declared its first preset, a template or stencil of a catalog that depends on it could no longer be saved if it used a preset of its own themes. The blocks of a catalog are now checked only once that catalog has a preset list itself. Presets of the catalogs it depends on can still be used, and are not copied into its list when that is started. A preset kept from 1.x in such a catalog no longer stops a catalog from getting its first one.
