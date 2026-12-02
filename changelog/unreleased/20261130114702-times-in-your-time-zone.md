---
type: feat
scopes: [ui]
audience: user
title: Every time on screen is shown in your own time zone.
---

Times were shown in UTC on most pages, sometimes without saying so, and in the browser's time zone
on a few. Every time on screen is now shown in the time zone of the browser you read it in, in the
interface language, with the UTC time in its tooltip; the public form too. Without JavaScript a
page shows UTC, labelled. A date typed into a filter or an API key's expiry is read in your time
zone. Generated documents keep their render time zone, and REST, MCP and logs keep ISO-8601 with
the offset.
