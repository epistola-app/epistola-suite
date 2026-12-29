---
type: fix
scopes: [security, api]
issues: [1682]
title: The REST API accepts your identity provider's bearer tokens, as documented.
---

An installation with OIDC refused every bearer token on the REST API with a 401, also with a correct
one, although the documentation and the Helm chart set it up: the part that reads the token was left
out at startup. Tokens are now accepted as documented, with the roles their groups or roles claim
gives. **Check `oidc.audiences` before upgrading** when other applications share your realm: without
it, a token the provider issued to any of them is accepted too, with the roles it carries. API keys
and signing in are unchanged, and an installation that uses OIDC for signing in only still refuses
bearer tokens.
