---
type: build
scopes: [build]
audience: dev
title: The build gets epistola-contract from our own registry, without a token.
---

Pre-releases of `epistola-contract` are no longer on Maven Central and npmjs. The build now reads them from `packages.epistola.app`, which is public: Gradle when Maven Central does not have the version, pnpm for everything of `@epistola.app`. The contract is now 2.2.0-rc.3.
