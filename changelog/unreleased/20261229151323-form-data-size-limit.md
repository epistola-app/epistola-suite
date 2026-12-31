---
type: fix
scopes: [generation]
issues: [1653]
title: The interactive generation form takes back at most 1 MB of data.
---

The form had no limit of its own on the data a preview or a submit sends back; more than
`epistola.generation.interactive.max-data-size` (default 1 MB, chart value
`generation.interactive.maxDataSize`), on top of what the caller filled in, is now refused with 413.
The form then shows again with what was typed, and says to shorten it. A form has its data checked at most 60
times a minute, more often than the page asks while someone types. Checking a long list with many
missing or wrong values is also much faster, on the form and in previews over the API. Nothing to
do on upgrade. Interactive generation is alpha.
