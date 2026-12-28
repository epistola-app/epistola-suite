---
type: feat
scopes: [themes, editor]
title: The theme editor shows the presets of the catalog, each in its real style.
---

Presets had two lists: the catalog's, which templates pick from, and one in each theme. A preset made in a theme could not be picked once the catalog had a list. A theme now shows the catalog's presets, each styled by this theme, inherited or not styled yet. **New preset** asks for a name, makes the key, and adds the preset to the catalog for all its themes and templates. A preset only a theme has keeps working and can be added to the catalog. The first preset a catalog gets this way brings along those its themes style and its templates and stencils use, so all of them can still be saved.

An open preset shows only what it sets or inherits; other properties are added one by one. Removing its style asks first and names the templates and stencils that use it, also in catalogs that depend on this one; the catalog's preset list shows this too. A color that is not set no longer looks black. The template editor no longer offers a preset for blocks its theme does not allow it on.
