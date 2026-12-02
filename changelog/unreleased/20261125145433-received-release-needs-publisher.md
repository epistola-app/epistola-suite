---
type: fix
scopes: [security, catalog]
audience: user
title: Adding a release to a catalog the tenant already has needs the publisher role.
---

Importing a catalog archive, installing from a registry or upgrading needed only permission to manage
catalogs, so a tenant administrator — who by design does not publish — could add a release of their
own content to an existing catalog, and generation without an environment would render it. Receiving
a release into a catalog the tenant already has, and deleting a release, now need `CATALOG_RELEASE`
(the publisher role); installing a catalog the tenant does not have yet is unchanged. A REST import
by a caller without it now answers 403. The screens that receive a release (the catalog's available
releases, an Epistola Exchange update, a registry) no longer offer it to someone without the role,
and say why instead. See EPIS-2026-011.
