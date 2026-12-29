---
type: fix
scopes: [themes, catalog]
audience: user
issues: [1675]
title: A catalog with a preset kept from 1.x that is no longer valid opens again.
---

Upgrading from 1.x copies the presets of a catalog's themes as they were. If one had a key or name that a catalog cannot have, such as "Small Print", its preset settings, and previews in that catalog, failed. They now open, so that the preset can be removed or replaced. Saving the list still asks for valid keys and names.
