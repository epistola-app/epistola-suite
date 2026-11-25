---
type: fix
scopes: [security, generation]
audience: user
title: Images that would exhaust the PDF renderer's memory are refused before they are decoded.
---

A small image file declaring a huge size (a PNG, or an SVG embedding one as a data URI) took the
render node down when a document used it. The renderer now reads an image's size from its header
before decoding it, and refuses one over 40 million pixels or whose size cannot be read: a strict
render fails, a preview shows a placeholder. See EPIS-2026-008.
