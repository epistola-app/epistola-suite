---
type: feat
scopes: [api, generation]
issues: [1746]
title: Ping tells an application whose pages may show its interactive forms (alpha).
---

`ping` with an application's API key lists, in `details.formEmbedOrigins`, the addresses whose pages may
show that application's forms in a frame. So an application can choose between a frame and a page of its
own, and say what is still to be set up, before anybody needs a form. The list is empty as long as no
address is allowed, or when the installation is not reached over https. Implements epistola-contract
2.2.0-rc.5.
