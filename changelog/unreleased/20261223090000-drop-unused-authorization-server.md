---
type: perf
scopes: [security, deployment]
audience: dev
title: The application no longer ships Spring's authorization server.
---

Epistola signs no tokens: it accepts those of your identity provider, and API keys. Spring's authorization server was packaged all the same, and its auto-configuration generated a 2048-bit RSA signing key at every start that nothing used. The library is gone from the application, which starts a little faster and has less to patch. Sign-in, bearer tokens and API keys work as before; `spring.security.oauth2.authorizationserver.*` properties, never documented for Epistola, no longer have an effect.
