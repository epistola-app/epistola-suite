---
type: feat
scopes: [rest-api, themes]
audience: dev
title: The REST API shows which theme a template renders with by default.
---

A template's `theme` names the theme its Default theme setting chooses, which a render uses after
the variant's own theme and before the release's default theme. A theme of the template's own
catalog is named by its key, one from another catalog also by that catalog's key. Until now only
the catalog archive held it.
