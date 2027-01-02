---
type: feat
scopes: [themes, editor, api, mcp]
issues: [1550]
title: A theme can inherit from other themes.
---

A theme can list the themes it inherits from, of its own catalog or of the catalogs it depends on, and
then holds only what differs. Everything else (styles, page settings, presets, spacing) is inherited, so
a change to the house style reaches every theme that inherits from it. A later theme in the list wins
over an earlier one, so a department can combine the house style with, for example, shared form styles.
The theme editor shows for each empty field what applies and from which theme, and a theme's usage lists
what uses it through another, and the themes that inherit from it. A release keeps rendering with the
themes it was published with. Over REST, `inheritsFrom` is on themes and `.../themes/{themeKey}/resolved` gives a theme with what it inherits;
`ping` lists the feature as `theme-inheritance`. Over MCP, `create_theme` and `update_theme` take
`inheritsFrom`, `get_theme` takes `resolved`, and `update_theme` can remove page settings and a
spacing unit so that they are inherited again.

It is optional: existing themes inherit from none and render as before.
