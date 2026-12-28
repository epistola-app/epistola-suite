---
type: fix
scopes: [security, deployment]
issues: [1576, 1598, 1599, 1600, 1601, 1602]
title: Refresh the container builder and Ubuntu run image.
---

Container builds use updated Paketo buildpacks and the Ubuntu Noble run image, including the glibc fix for CVE-2026-136270. Version-scoped VEX assessments document why five Go HTTP and multipart CVEs in the existing launcher and startup helpers are unreachable in Epistola. Installations receive the image updates by upgrading to a release built with these images.
