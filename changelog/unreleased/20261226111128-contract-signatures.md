---
type: build
scopes: [build]
audience: dev
title: The build accepts epistola-contract only with Epistola's signature.
---

Gradle checks every `app.epistola.contract` artifact against Epistola's public signing key, which is kept in the repository, and stops when a signature is missing, made with another key, or does not match the file. It does not matter which repository the artifact came from. A contract you built yourself is accepted under a `-local.<suffix>` version.
