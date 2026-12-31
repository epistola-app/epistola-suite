---
type: fix
scopes: [editor, ui]
audience: user
issues: [1724, 1678]
title: The editor on a page works after going back to that page.
---

Going back to the page of a data type, to a template's data contract or to the organise page after
the browser had loaded another page anew, or after an upgrade, showed the editor as it was, but its
buttons did nothing. Such a page is now loaded again. Someone who then chooses to stay on the page
they were on, because it has unsaved changes, keeps that page and its address.
