---
type: fix
scopes: [generation, themes]
title: A font is read from the catalog of the template or theme that sets it.
---

When a template used a theme of another catalog, a published document looked up every font in the theme's catalog, also a font set in the template itself. It could be drawn in another font with the same key, or in the built-in font, while the preview showed the right one. A preview could in turn show another release of a theme's font than the published document. Both now read a font as the template or theme that sets it names it. This also applies to releases that are already published: a document generated from one now uses the font the preview showed, so its line breaks and page count can change.
