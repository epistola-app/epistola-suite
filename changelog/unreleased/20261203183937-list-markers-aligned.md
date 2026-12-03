---
type: fix
scopes: [generation, editor]
audience: user
issues: [1509]
title: List bullets and numbers line up, and follow centred text.
---

In centred or right-aligned text a list's bullets and numbers stayed at the left margin while its
text was centred; they now move with the text. In left-aligned text every list starts its text at
the same place, where a numbered, a roman and a bulleted list each started theirs elsewhere, and
the editor shows lists where the PDF puts them. This comes with rendering defaults version 9:
drafts and new releases use it, and a release cut before renders as it did.
