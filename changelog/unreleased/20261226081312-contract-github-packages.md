---
type: build
scopes: [build, ci]
audience: dev
title: The build can use a pre-release of epistola-contract from GitHub Packages.
---

Pre-releases of `epistola-contract` are no longer published to Maven Central. With a GitHub token, in
`GITHUB_TOKEN` or the Gradle property `githubPackagesToken`, the build reads them from GitHub Packages.
A build on a released contract needs no token.
