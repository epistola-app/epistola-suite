---
type: fix
scopes: [security, api]
issues: [1682]
title: The REST API accepts your identity provider's bearer tokens once an audience is set.
---

An installation with OIDC refused every bearer token on the REST API with a 401, also a correct one,
although the documentation and the Helm chart set it up: the part that reads the token was left out
at startup. A token is now accepted when it is issued for Epistola, with the roles its groups or
roles claim gives. **To use them, set `oidc.audiences`** (or
`spring.security.oauth2.resourceserver.jwt.audiences`) and have your provider name it in the token's
`aud`. Without it bearer tokens are still refused, because a token issued to any other application of
your realm would be accepted too.

An installation with `oidc.backchannelBaseUrl` accepted bearer tokens already and keeps doing so, also
without an audience; it logs a warning until one is set. API keys and signing in are unchanged.
