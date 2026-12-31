---
type: feat
scopes: [api]
issues: [1617]
title: An API client can ask which features a server supports.
---

`POST /api/ping` now lists the server's features for an authenticated caller, in `details.features`, so an integration can check for one before relying on it instead of comparing version numbers. The list says what this version of Suite can do, whatever a tenant has turned on or off. It includes `interactive-generation`.
