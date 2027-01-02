---
type: fix
scopes: [generation, stencils]
title: A stencil keeps the fonts, images and stencils it was made with.
---

A stencil of another catalog can use a font, image or stencil of a third one. A published document looked those up as the template's catalog names them, or in the latest release when that names nothing. So a document could change font or lose an image when the third catalog published a release, without anything being published for the document itself. They now come from the release the stencil was made with, in a preview and in a published document alike. In a preview, a stencil read from a draft of its catalog shows that draft's images. This also applies to releases that are already published.

An image or font that a stencil uses can no longer be deleted: only templates, themes and catalog details counted as uses. A font that only a theme's style preset uses is now recorded as a dependency of the catalog, like one its document styles use.
