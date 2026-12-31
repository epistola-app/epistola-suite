---
type: fix
scopes: [catalog, themes, stencils]
audience: user
issues: [1670]
title: A preview through another catalog's draft uses the releases that draft depends on.
---

A draft can depend on another catalog's draft. What that draft uses from a third catalog, such as a font, an image or a stencil, was read from the third catalog's latest work, also when the draft pins a release of it. The preview now reads the pinned release, as the published version does. The same goes for a draft that draft names, also when the catalog itself uses a release of it.
