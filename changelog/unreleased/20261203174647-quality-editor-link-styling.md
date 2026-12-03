---
type: fix
scopes: [quality, ui]
audience: user
issues: [1513]
title: Opening a template from the quality report shows the editor with its styling.
---

The template links in the quality report and the finding's "Open in editor" button swapped the
editor into the current page, so it came up without its stylesheet and layout. They now open it as
a page of its own, as the template page always did.
