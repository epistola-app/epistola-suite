---
type: fix
scopes: [generation]
audience: user
title: The interactive generation form can no longer be submitted before its fields have loaded.
---

On a slow connection the Submit button worked before the fields were on the page. A click then sent the details as they had been filled in beforehand, without the person seeing them, or came back with a message about missing fields. Submit and Preview now become available once the fields are there, and the page says it is loading until then. Interactive generation is alpha.
