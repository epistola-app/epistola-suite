---
type: fix
scopes: [editor, ui]
issues: [1678]
title: Browsers load the data contract editor, the interactive form and the organise page of the running version.
---

These pages loaded their editor by an address without a version, which browsers keep for a year, so
after an upgrade a browser could go on running the previous version's editor in the new page. The
page now names the version it needs, as the template and theme editors already did. A tab left open
during an upgrade keeps the editor it has until it is reloaded.
