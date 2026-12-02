---
type: feat
scopes: [api, templates]
audience: dev
title: The REST API shows a template's own default theme.
---

`getTemplate` and the other template responses now carry `theme`, the theme the template's Default
theme setting names (contract 2.2.0, `TemplateDto.theme`): its key and, for a theme from another
catalog, that catalog's alias. A render uses it after the variant's own theme and before the
release's default theme. It was already part of the template's catalog content and visible in the UI
and MCP, but an API client could not read it without unpacking the catalog archive. Templates that
name no theme leave it out.
