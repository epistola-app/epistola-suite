---
type: fix
scopes: [editor]
audience: user
title: Creating a stencil or uploading an image from the template editor works again.
---

Since 2.0.0 the editor's stencil picker (Create New) and image picker (upload) sent their requests
to tenant-wide addresses that resources are no longer created at, so both failed with "Resource
not found" and nothing was created. They now create the stencil in the template's catalog and
upload the image to the catalog the picker shows.
