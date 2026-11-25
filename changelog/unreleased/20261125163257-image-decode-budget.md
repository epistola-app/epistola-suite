---
type: fix
scopes: [security, generation, assets]
audience: user
title: Images that would exhaust the PDF renderer's memory are refused before they are decoded.
---

The pixel limit for images could be bypassed: a PNG with an unusual header byte, or an SVG embedding a
huge image as a data URI, was accepted and then took the render node down when a document used it.
Image sizes are now read from the header both when an image is uploaded or imported and right before
a document renders it; an image whose size cannot be read, or that embeds one over the limit, is
refused. An image that cannot be read now fails to upload — save it again as an ordinary PNG, JPEG or
WebP. See EPIS-2026-008.
