---
type: perf
scopes: [ui]
title: Pages render without looking each link up as a static file.
---

To give stylesheets and scripts a version in their address, every link on a page was checked against the static files, including the links to other pages, which can never be one. Each such check searched the application's static folders and was repeated on the next render. Only links under the versioned paths (`/css`, `/js`, `/design-system`, `/editor`) are checked now. In our tests a link to another page cost half a millisecond of processor time, and the home page alone holds 26 of them; pages with long lists hold many more.
