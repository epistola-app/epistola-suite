---
type: feat
scopes: [api, generation]
issues: [1618]
title: A preview over the API can mark missing, invalid and used data instead of refusing it.
---

`POST /documents/preview` takes `dataHandling` (alpha). With `missing: mark` or `invalid: mark` it renders although required data is missing or supplied data is wrong, and marks each place in the PDF that needs or shows it. With `used: mark` it highlights where data is shown and where it only decides what is shown. Each works on its own, for a release, a draft and through an environment, and a legend explains the markings. Without it a preview is as before, and generating a document still refuses such data. `POST /api/ping` lists the feature as `preview-data-handling`.
