---
type: fix
scopes: [security, logs, audit]
audience: user
title: A tenant's Logs and Audit pages no longer show other tenants' activity.
---

Both pages also listed every row that carried no tenant. Such rows are written by work for the
whole installation — every sign-in with the user's email address, workers that serve all tenants,
creating or deleting a tenant — so a tenant administrator could see other tenants and their users.
A tenant's pages now list that tenant's rows only; the rows without a tenant remain visible to the
installation administrator and the platform observer. See EPIS-2026-012.
