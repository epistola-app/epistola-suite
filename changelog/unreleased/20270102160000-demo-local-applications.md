---
type: feat
scopes: [demo, generation]
issues: [1746]
title: An application developed next to the demo can show its forms without setting anything up.
---

With `epistola.generation.interactive.allow-http-localhost` on, as in the `local` profile, the demo lets
pages on `http://localhost:4200`, `:8080` and `:4180` show the forms of its "Demo application" and get
people back from them. `epistola.demo.local-applications` names other addresses. Nothing changes for a
demo that others can reach.
