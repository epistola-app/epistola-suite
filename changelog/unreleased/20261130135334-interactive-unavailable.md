---
type: fix
scopes: [generation]
maturity: alpha
breaking: true
title: Interactive generation refuses a request that must have a form when none can be served.
---

When the installation has no `epistola.generation.interactive.public-base-url`, or the tenant has
the `interactive-generation` feature off, a request that needed a person to complete its data was
rendered from the caller's data instead. It is now refused with a validation error on
`interactive.trigger`: always with `trigger: always`, and with `trigger: incomplete` when the data
is incomplete. A `trigger: incomplete` request with complete data still renders, as before. Both
are logged as a warning.
