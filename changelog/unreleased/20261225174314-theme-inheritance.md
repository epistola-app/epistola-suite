---
type: feat
scopes: [themes, editor, api, mcp]
issues: [1550]
title: A theme can be based on another theme.
---

A theme can name another theme as its base, from its own catalog or from one it depends on, and then
holds only what differs. Everything else (styles, page settings, presets, spacing) is inherited, so a
change to the house style reaches every theme based on it. The theme editor shows for each empty
field what applies and from which theme, and a theme's usage lists what uses it through another. A release keeps rendering with the bases it was published
with. Over REST, `basedOn` is on themes and `.../themes/{themeKey}/resolved` gives a theme with what
it inherits; `ping` lists the feature as `theme-inheritance`. Over MCP, `create_theme` and
`update_theme` take `basedOn`, and `get_theme` takes `resolved`.

Existing themes have no base and render as before.
