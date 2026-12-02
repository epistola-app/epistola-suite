---
type: fix
scopes: [api, environments]
title: An environment's deployment history names each release by its id again.
---

`GET /environments/{environmentKey}/deployment-history` returned an empty `releaseId` on every
event since 2.0.0, although the id was recorded with each deploy and undeploy. Each event now
carries the `releaseId` of the release or draft it was about, as the contract requires.
