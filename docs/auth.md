# Authentication

Epistola Suite uses **bean-driven authentication** that adapts to the runtime environment based on which Spring beans are present:

| Bean Present                   | Authentication Method                                     | Provided By                                                                                       |
| ------------------------------ | --------------------------------------------------------- | ------------------------------------------------------------------------------------------------- |
| `UserDetailsService`           | Form-based login with configurable users                  | `LocalUserDetailsService` (`local` / `localauth` profiles)                                        |
| `ClientRegistrationRepository` | OAuth2/OIDC (Keycloak, authentik, any compliant provider) | Spring Security auto-config from `spring.security.oauth2.*` (the `keycloak` profile, or env vars) |
| Neither                        | **Startup failure** — safety validator blocks             | —                                                                                                 |

OIDC login is **provider-neutral**: it activates for any registration id, so the provider is a
deployment choice, not a code change. For **local development** the `keycloak` profile bundles a
ready-to-use registration against a local Keycloak (opt in with `local,keycloak`; it lives in
`application-local.yaml`). Every other environment — staging, production, and any provider such as
**authentik** — is configured purely through the standard `spring.security.oauth2.client.*`
properties / env vars, which the Helm chart emits. See [authentik-setup.md](authentik-setup.md).

## How It Works

Authentication methods are **not determined by profile name checks**. Instead:

1. **`LocalUserDetailsService`** is annotated `@Profile("local | localauth")` — it's the single source of truth for which profiles get form login.
2. **`SecurityConfig`** and **`LoginHandler`** check for `UserDetailsService` bean presence (not profile names).
3. **`OAuth2UserProvisioningService`** is provider-neutral and registered unconditionally; it is only invoked through `SecurityConfig`'s `oauth2Login`, which is wired solely when a `ClientRegistrationRepository` bean exists — so it stays inert unless OAuth2 is configured.

Adding a new form-login profile only requires updating `LocalUserDetailsService`'s `@Profile` annotation.

## Profile Composition

Profiles are orthogonal — each controls a single concern:

| Profile     | Concern                                                                                                                                                                      |
| ----------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `local`     | Dev experience: devtools, filesystem serving, editor watch. Implies form login + demo data.                                                                                  |
| `localauth` | Form login with configurable users (env-var overridable)                                                                                                                     |
| `keycloak`  | **Local-dev only** — adds an OAuth2/OIDC registration against a local Keycloak. Opt in with `local,keycloak`. Staging/production OIDC comes from env vars, not this profile. |
| `demo`      | Demo data, a personal tenant per signed-in user, and the optional API shared secret                                                                                          |
| `prod`      | Production hardening: flyway clean disabled, tuned concurrency                                                                                                               |

### Environment Matrix

Staging/production run in Kubernetes, where the Helm chart supplies the OIDC registration via
`SPRING_SECURITY_OAUTH2_*` env vars — so they do **not** use the `keycloak` profile.

| Environment      | Profiles         | OIDC source        | Auth         | Demo |
| ---------------- | ---------------- | ------------------ | ------------ | ---- |
| Local dev        | `local`          | —                  | Form login   | yes  |
| Local + Keycloak | `local,keycloak` | `keycloak` profile | Form + OAuth | yes  |
| Test/Staging     | `demo`           | Helm `oidc.*` env  | OAuth2 only  | yes  |
| Test/Staging     | `demo,localauth` | Helm `oidc.*` env  | Both         | yes  |
| Production       | `prod`           | Helm `oidc.*` env  | OAuth2 only  | no   |

## Safety Guards

### AuthenticationSafetyValidator

A `SmartInitializingSingleton` that runs at startup and fails fast if:

- **In-memory users in production**: `local` or `localauth` profile combined with `prod` → blocks startup.
- **No authentication configured**: Neither `UserDetailsService` nor `ClientRegistrationRepository` exists → blocks startup (all requests would 403).

Skipped in `test` profile (tests use permit-all security).

### UserDetailsServiceAutoConfiguration Excluded

Spring Boot's `UserDetailsServiceAutoConfiguration` is excluded to prevent it from creating a default `InMemoryUserDetailsManager` with a random password when no profile provides a `UserDetailsService`. This ensures the safety validator catches the "no auth" case.

## Local Development

Start the application with the `local` profile:

```bash
./gradlew :apps:epistola:bootRun --args='--spring.profiles.active=local'
```

Default test accounts (configured in `application-local.yaml`):

| Username      | Password | Description                             |
| ------------- | -------- | --------------------------------------- |
| `admin@local` | `admin`  | Admin user with access to all tenants   |
| `user@local`  | `user`   | Regular user with access to demo-tenant |

## Local Auth Profile

The `localauth` profile provides form-based login with **configurable** users, suitable for staging/test environments where you need form login alongside OIDC (OIDC comes from env vars):

```bash
SPRING_PROFILES_ACTIVE=demo,localauth
```

Override credentials via environment variables:

| Variable                        | Default       |
| ------------------------------- | ------------- |
| `LOCAL_AUTH_ADMIN_USERNAME`     | `admin@local` |
| `LOCAL_AUTH_ADMIN_PASSWORD`     | `admin`       |
| `LOCAL_AUTH_ADMIN_DISPLAY_NAME` | `Local Admin` |
| `LOCAL_AUTH_ADMIN_TENANT`       | `demo`        |
| `LOCAL_AUTH_USER_USERNAME`      | `user@local`  |
| `LOCAL_AUTH_USER_PASSWORD`      | `user`        |
| `LOCAL_AUTH_USER_DISPLAY_NAME`  | `Local User`  |
| `LOCAL_AUTH_USER_TENANT`        | `demo`        |

**Set both passwords anywhere but on a developer's machine.** The defaults `admin` and `user` are
public, and the admin holds every platform role. Unless the `local` profile is active too, the
application refuses to start while a local user still has one of them
(`AuthenticationSafetyValidator`); with Helm, set them through `config.env`. `localauth` is never
combined with `prod`.

## Demo Profile

The `demo` profile loads demo data (tenant, themes, templates) and adds two demo-only behaviours on
top: a personal tenant per signed-in user, and an optional shared secret for the REST API. It does
not change which authentication mechanisms exist. In staging/production, OIDC is supplied by env
vars (Helm), so `demo` is combined with `prod` and/or `localauth` rather than a `keycloak` profile:

```bash
# OAuth2 (from env vars) + demo data
SPRING_PROFILES_ACTIVE=demo

# OAuth2 + form login + demo data
SPRING_PROFILES_ACTIVE=demo,localauth
```

**It only works on the `-demo` image** — see below.

### Two images

Demo mode is not a data-loading convenience. It gives every person who logs in a tenant of their
own, and can carry a shared secret that authenticates every `/api` endpoint against every tenant
with every permission. A profile flag is a weak boundary for that: anyone who can edit a
deployment's environment is one variable away from it.

So it is a **separate application**:

| Image                           | Built from           | `SPRING_PROFILES_ACTIVE=demo` |
| ------------------------------- | -------------------- | ----------------------------- |
| `epistola-suite:{version}`      | `apps/epistola`      | **refuses to start**          |
| `epistola-suite:{version}-demo` | `apps/epistola-demo` | enables demo mode             |

`apps/epistola-demo` depends on `apps/epistola` and adds demo mode on top — the demo classes, the
`demo` profile's configuration, and the bundled demo catalog. The production image contains none of
it, so no amount of configuration can turn a production install into a demo: the code is not there
to configure. Because the artifact is the boundary rather than the profile, `demo` and `prod` remain
freely combinable, and a public demo keeps its production hardening.

`DemoProfileImageValidator` turns the wrong-image mistake into a boot failure. Spring is perfectly
happy with a profile no configuration file or bean responds to, so an operator who set `demo` on the
production image would otherwise get a normal install, no demo data and no explanation, and might
reasonably conclude demo mode was broken rather than absent. Each app tests the branch that is true
for it — `apps/epistola` asserts the failure against its own classpath, `apps/epistola-demo` the
pass — so neither has to stub anything.

Two seams keep `apps/epistola` from naming demo mode at all, which is what makes leaving it out
possible: the shared-secret filter reaches the `/api` chain through the `ApiPreAuthenticationFilter`
marker in `modules/rest-api`, and the landing through `PostLoginTargetResolver` in
`modules/epistola-core`. Neither mentions the demo.

Running a demo locally:

```bash
./gradlew :apps:epistola-demo:bootRun --args='--spring.profiles.active=demo,local,localauth'
```

### A tenant per user

When `epistola.demo.enabled=true` and an OIDC login carries **no** `/epistola/` groups and no flat
roles, `DemoLoginMembershipResolver` gives that person a tenant of their own. The key is their email
address's local part, then a short hash of the whole address:

| Email                | Tenant key          |                                       |
| -------------------- | ------------------- | ------------------------------------- |
| `sander@degroot.dev` | `sander-665cdb`     |                                       |
| `j.doe+test@acme.io` | `j-doe-test-6f7f03` |                                       |
| `j.doe.test@acme.io` | `j-doe-test-9db5b1` | same label, different address         |
| `admin@acme.io`      | `admin-94039b`      | reserved words are fine with a suffix |
| `1st@acme.io`        | `u-1st-a5752e`      | a key must start with a letter        |
| `日本@example.jp`    | `u-6196c7`          | nothing ASCII in the local part       |

The tenant is named after the address that created it, and a new one is seeded with the bundled demo
catalog plus `staging` and `production` environments.

**Every** key is hashed, not only the ones that would otherwise clash. That makes uniqueness a
property of the key rather than something to check for on each login, and it is why a reserved word,
a leading digit or a local part with no ASCII in it all just work — the label in front of the hash is
free to be whatever is readable, or nothing at all.

#### The key derivation, exactly

Deliberately reproducible without the application — no salt, no secret, no installation-specific
input. This is an identifier, not a credential: it exists so two addresses cannot land in one
tenant, and nothing is protected by its being hard to guess.

Given a raw address:

1. **Normalize.** Trim surrounding whitespace, lowercase. Everything below uses this form, including
   the hash input.
2. **Split on the first `@`.** The part before it is the _local part_; the part after it is the
   _domain_. If either is empty or whitespace, there is no key — stop.
3. **Slugify the local part** into a _label_: replace every run of characters outside `[a-z0-9]` with
   a single `-`, then strip any leading and trailing `-`.
4. **Make the label able to lead.** A `TenantKey` must start with a letter, and the label leads, so:
   an empty label becomes `u`; a label starting with a digit is prefixed with `u-`; otherwise it is
   used as is. Call the result the _stem_.
5. **Truncate the stem** to 56 characters (63 − 6 for the hash − 1 for the separator), then strip a
   trailing `-` again. This second strip matters: truncating can land on a hyphen, and `a--b` is not
   a valid key.
6. **Hash.** Take the first 6 hex characters of `sha256` over the normalized address, as UTF-8.
7. **Join** with a hyphen: `<stem>-<hash>`.

```bash
# step 6, on its own
printf %s "sander@degroot.dev" | sha256sum | cut -c1-6    # 665cdb   (shasum -a 256 on macOS)
```

A reference implementation of the whole thing:

```python
import hashlib, re

def tenant_key(raw_email: str) -> str | None:
    email = raw_email.strip().lower()
    local, sep, domain = email.partition("@")
    if not sep or not local.strip() or not domain.strip():
        return None
    label = re.sub(r"[^a-z0-9]+", "-", local).strip("-")
    stem = "u" if not label else (label if label[0].isalpha() else f"u-{label}")
    head = stem[:56].strip("-")
    return f"{head}-{hashlib.sha256(email.encode()).hexdigest()[:6]}"
```

Worked examples, one per branch:

| Email                | Label        | Stem         | Key                 |
| -------------------- | ------------ | ------------ | ------------------- |
| `sander@degroot.dev` | `sander`     | `sander`     | `sander-665cdb`     |
| `j.doe+test@acme.io` | `j-doe-test` | `j-doe-test` | `j-doe-test-6f7f03` |
| `admin@acme.io`      | `admin`      | `admin`      | `admin-94039b`      |
| `1st@acme.io`        | `1st`        | `u-1st`      | `u-1st-a5752e`      |
| `日本@example.jp`    | _(empty)_    | `u`          | `u-6196c7`          |
| `a@b@c.com`          | `a`          | `a`          | `a-a2f315`          |

Every step above is pinned by `DemoTenantKeyDerivationTest`, including the two that are easy to get
wrong — the second `-` strip in step 5, and the fallback prefix counting against the cap — so this
documentation cannot drift from the code without a test failing.

#### What they can do

| Tenant                | Roles                                                |
| --------------------- | ---------------------------------------------------- |
| Their own             | every `TenantRole`, including `TENANT_ADMINISTRATOR` |
| The shared `demo` one | every `TenantRole` **except** `TENANT_ADMINISTRATOR` |
| Globally / platform   | none                                                 |

They also get read/write on the shared `demo` tenant because that is where the showcase content
lives — the demo catalog's quality showcase, the seeded findings, the banner — so a visitor who only
ever saw their own sandbox would miss most of what the demo is for. Not administration, though:
`TENANT_ADMINISTRATOR` is what carries `TENANT_SETTINGS`, `CREDENTIALS_MANAGE` and
`CATALOG_MANAGE`, and a shared tenant any visitor could reconfigure is a demo that
breaks for everyone else. Their own tenant is where they get to be an administrator.

No global and no platform roles is what stops a demo user seeing a _third_ person's tenant
(`ListTenants` filters on membership when there are no global roles and no `TENANT_MANAGER`) or
creating further tenants (`CreateTenant` requires `TENANT_MANAGER`). Roles the identity provider
grants take precedence: the resolver is only consulted when the token carried none, and platform
roles from the token survive it.

#### Landing straight in their own tenant

With demo mode on, a login lands the visitor in `/tenants/<their own>` instead of the tenant picker.
Everywhere else the picker is right — a customer works across several tenants and should choose. A
demo visitor has one that is theirs, so choosing is a click between them and the product.

This is a **post-login** decision, not a redirect on `GET /`. `DemoPostLoginTarget` implements
`PostLoginTargetResolver`, which `PopupAwareAuthenticationSuccessHandler` consults for the default
success URL. Two consequences follow, both deliberate:

- **A saved request still wins.** Someone bounced to the login page from a deep link goes back to
  that link, not to their tenant.
- **The tenant list stays reachable.** The list _is_ `GET /` — there is no `GET /tenants` — and
  "Switch tenant" in the nav, "Back to tenants" in the platform banner and the error pages' "Back to
  Home" all point there. Redirecting the route would make the switcher a no-op and put the shared
  `demo` tenant out of reach, which is the one every demo user was just granted read/write on.
  `DemoTenantListReachableIT` guards this.

When there is no personal tenant to land in — a principal whose memberships came from the identity
provider rather than from this resolver — the resolver declines and login lands on `/` as usual.

This applies to the **OIDC** path only. Form-login users (`local` / `localauth`) keep taking their
tenant from `epistola.auth.local-users`.

> Note that `local` also sets `epistola.demo.enabled=true`, so local development gets this behaviour
> too — via Keycloak, not via form login.

## Platform administration

Platform roles (`PlatformRole`, from `/epistola/platform/{role}` groups or `platform-roles` of a
local user) apply across tenants. `INSTALLATION_ADMINISTRATOR` sets the site banner, forgets
cluster nodes and reviews what the installation shares with Epistola; `TENANT_MANAGER` creates and
deletes tenants; `SUPPORT_DESK` (group `/epistola/platform/support-desk`) works the support desk,
Platform → Support requests. A tenant is created with a name and an ID only; its catalogs start under `local`.

The **namespaces** a tenant holds (ADR 0034, section 3, and its amendment of 2026-11-03) are the
tenant's own to manage, not the platform's: its administrator (`INTEGRATIONS_MANAGE`, the
permission of the Exchange connection) opens **Settings, Authorities & namespaces**
(`/tenants/{tenant}/authorities`), which lists `local`, the Exchange connection's namespaces and
each domain with its own, and adds a namespace under a domain or removes one once no catalog the
tenant authors is named in it. The commands (`GrantTenantNamespace`, `RevokeTenantNamespace`) and
the reads (`ListNamespaceGrants`, `GetTenantAuthorities`) are `RequiresPermission(INTEGRATIONS_MANAGE)`;
a platform administrator who is not the tenant's administrator gets the standard 403. A namespace
under `exchange.epistola.app` comes only from the Exchange connection: it is not added by hand, and
one the connection grants is not removed by hand. Every member sees what the tenant holds where
they name a catalog (`ListHeldNamespaces`, `CATALOG_VIEW`). The demo grants the `demo` tenant
`exchange.epistola.app/demo` on every start (`SeedTenantNamespace`, `SystemInternal`); its personal
tenants hold none and name their catalogs under `local`. See `docs/catalog-versioning.md`, "Who
names a catalog". A domain namespace is a claim the tenant makes, not one Epistola verifies:
releasing and publishing to a registry need the namespace held, and on an installation hosting
several organisations each gets its own registry or prefix (`docs/catalog-registry.md`).

## Production (OAuth2/OIDC)

Production uses OAuth2/OIDC with any compliant provider (Keycloak, authentik, …). The registration
is supplied entirely through env vars — there is **no** `keycloak` profile in production. The Helm
chart emits these from its `oidc.*` values; to configure by hand, set (with `<REG>` = your
`oidc.registrationId`, e.g. `KEYCLOAK` or `AUTHENTIK`):

```bash
export SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_<REG>_CLIENTID=epistola-suite
export SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_<REG>_CLIENTSECRET=<your-secret>
export SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_<REG>_SCOPE=openid,profile,email
export SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_<REG>_ISSUERURI=https://sso.example.com/realms/epistola
export SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUERURI=https://sso.example.com/realms/epistola
export SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_AUDIENCES=epistola-suite # recommended, see below
```

Activate profiles (no `keycloak`):

```bash
SPRING_PROFILES_ACTIVE=prod
```

The presence of the registration properties enables OIDC login; the `prod` profile provides
production hardening (flyway clean disabled, tuned concurrency). See
[keycloak-setup.md](keycloak-setup.md) / [authentik-setup.md](authentik-setup.md).

**Systems call the REST API with an API key.** Bearer tokens from the identity provider are accepted
only on an installation with `epistola.auth.oidc.backchannel-base-url` (Helm:
`oidc.backchannelBaseUrl`); on any other a token gets a 401, whatever else is set. Such a token
belongs to no application: it has the roles its claims give and sees every document of the tenant.
Tokens held to one application are planned
([#1434](https://github.com/epistola-app/epistola-suite/issues/1434)).

**Hold bearer tokens to Epistola's audience.** With
`spring.security.oauth2.resourceserver.jwt.audiences` set (Helm: `oidc.audiences`), a token on the
REST API is accepted only when its `aud` claim names one of them (`JwtAudiencePolicy`). Without it
only the issuer is checked, as in earlier releases, and the boot logs a warning: an identity
provider's realm usually serves several applications with one issuer, and a token issued to any of
them is then accepted here with the roles it carries. Recommended whenever the realm is shared; the
provider must put the audience in Epistola's tokens (Keycloak: an audience mapper,
[keycloak-setup.md](keycloak-setup.md#api-tokens-and-the-audience-recommended-for-a-shared-realm);
authentik puts the provider's client id in `aud`).

### Silent Sign-In

A user who already has a session at the identity provider is signed in without clicking the SSO
button. The first visit to `/login` in a session (usually a bounce off a protected page) redirects to
`/oauth2/authorization/<registrationId>?silent=true`, which sends the provider an OIDC `prompt=none`
request:

- **Provider session alive** — the provider redirects straight back with a code, and the user lands
  on the page they originally asked for.
- **No provider session** — the provider answers `login_required` (or `interaction_required`,
  `consent_required`, `account_selection_required`). `SsoLoginFailureHandler` sends the user to the
  normal login page, without an error banner. Any other SSO error goes to `/login?error=sso`; see
  [OAuth2 Login Fails](#oauth2-login-fails).

`LoginHandler` skips the attempt when:

- it was already made in this session (the resolver records it, so a declined attempt cannot loop)
- the URL carries `?logout` or `?error`
- the user is already signed in
- the page is loaded inside an iframe (`Sec-Fetch-Dest: iframe`), because providers refuse framing

The session-expiry popup (`/login?popup=true`) keeps popup mode through the attempt, so it renews
without a click and closes itself.

Logout must end the provider session, or the next page view would silently sign the user back in.
Logout always lands on `/login?logout`, both after RP-initiated logout at the provider's
`end_session_endpoint` and when the provider has none. Registrations built for
`backchannel-base-url` carry the discovered `end_session_endpoint` too.

Whether RP-initiated logout ends the provider session is provider configuration:

- **Keycloak** ends the SSO session by default.
- **authentik** does not with its bundled provider invalidation flow. Configure it as described in
  [authentik-setup.md](authentik-setup.md#logout).

Set `epistola.auth.oidc.silent-login=false` (Helm `oidc.silentLogin: false`) for a provider that
mishandles `prompt=none`.

### AuthProvider Derivation

The `AuthProvider` stored on `User` records is derived from the OAuth2 registration ID:

| Registration ID | AuthProvider   |
| --------------- | -------------- |
| `keycloak`      | `KEYCLOAK`     |
| anything else   | `GENERIC_OIDC` |

No configuration property is needed — the registration ID from the OAuth2 login flow is used directly.

### Keycloak Setup

See [docs/keycloak-setup.md](keycloak-setup.md) for detailed Keycloak configuration including group-based authorization and the hierarchical group path convention, or [docs/authentik-setup.md](authentik-setup.md) for authentik.

### Roles come from the token

Every OIDC login grants exactly the tenant, global and platform roles in that login's token. The roles
stored in `tenant_memberships` by earlier logins are a record, never a fallback: a user whose groups
are all removed at the identity provider has no tenant access at their next login. (Demo mode's
login resolver is the one exception, and only when the token carries no tenant or global roles.)

### Auto-Provisioning

When a user logs in via OAuth2 for the first time, they are automatically created in the database. This is enabled by default in the `keycloak` profile:

```yaml
epistola:
  auth:
    auto-provision: true # Default in keycloak profile
```

Disable this to require manual user creation before login.

## Configuration Properties

| Property                                  | Default            | Description                                                                                                                |
| ----------------------------------------- | ------------------ | -------------------------------------------------------------------------------------------------------------------------- |
| `epistola.auth.auto-provision`            | `true`             | Auto-provision OAuth2 users on first login                                                                                 |
| `epistola.auth.oidc.sso-button-label`     | `Sign in with SSO` | Label on the SSO login button (e.g. `Sign in with authentik`)                                                              |
| `epistola.auth.oidc.silent-login`         | `true`             | Try a silent SSO sign-in before showing the login page                                                                     |
| `epistola.auth.oidc.backchannel-base-url` | _(none)_           | Internal base URL for server-to-server OIDC calls (split-horizon). Setting it also makes the REST API accept bearer tokens |

## The interactive generation form (no sign-in)

`/forms/{requestId}` is the one page reachable without signing in (contract ADR 0011, alpha, behind
the `interactive-generation` toggle). The person filling it in has no Epistola account; the caller
that created the generation request authenticated them and handed them a link.

- **The link** is `/forms/{requestId}?authCode={code}`, a code signed by the installation over the
  request, its expiry (`epistola.generation.interactive.link-lifetime`, 15 minutes) and a nonce. It
  opens the form once. `getGenerationJobStatus` hands out a fresh one on every call
  (epistola-contract#134).
- **Opening it** redeems the code into a form session: a signed cookie `epistola_form`, scoped to
  `/forms/{requestId}`, `HttpOnly`, `SameSite=Lax`, `Secure` behind an https public base URL (see
  below for a form in a frame). Its
  expiry slides with every request (`session-idle-timeout`, 60 minutes) and never passes the
  request's wait. The response redirects to the clean URL, so the code never stays in the address
  bar or the history.
- **Every post** (submit, cancel, preview) carries a guard signed over the request, written only
  into the form's own page, and is refused when the browser says another site or host made it
  (`Sec-Fetch-Site`). With the `SameSite=Lax` cookie, that replaces Spring's CSRF token, which
  this chain (`InteractiveFormSecurityConfig`) does not use; it creates no HTTP session either.
- **In a frame.** Only the pages an application's administrator lists (Form embedding addresses) may
  show its forms: they are the form's `frame-ancestors`, and everyone else gets `'none'`. Opened in
  such a frame (`Sec-Fetch-Dest`), the cookie is `SameSite=None; Secure; Partitioned`: a browser
  sends it there, and keeps one for each site around the form. That gives up what `Lax` does against
  posts from elsewhere, and leaves the guard, `Sec-Fetch-Site` and `frame-ancestors`. The signed-in
  UI and its cookies do not change. A link that was used opens the form again for who has a live
  session on it, as the page around the form asks for the same link when it loads again.
- The core commands check the session themselves, so nothing reaches a form by its request id alone.
  Anything that is not a live session on an existing form gets one neutral page. The page sends
  `Referrer-Policy: no-referrer`, `Cache-Control: no-store` and the UI's content security policy.
- The editor's static bundles (`/editor/**`) are reachable without signing in, because the form page
  loads one. They are code, not data.
- **The preview is the renderer, reachable without signing in**, so it is bounded per node: each
  form one preview at a time and 20 a minute, its data checked at most 60 times a minute and taken
  back up to `max-data-size` (1 MB), all forms together `preview-concurrency` (4) at once.
  Beyond that the form gets 429 with `Retry-After`. Previews render on the request thread, outside
  the job queue, so this bound is what keeps them from crowding out the queue's renders.

## Following a generation job from the UI

"Generate document" on a template's page (`TemplateGenerationHandler`) dispatches the same
`GenerateDocument` the REST API does, and then shows the job on a page of its own until its PDF can
be downloaded. A person may hold `DOCUMENT_VIEW`, which reads every document in the tenant, including the
ones applications generated, so the job's page (`…/templates/{key}/jobs/{token}`) and its
`/document` and `/cancel` routes never take a bare request id.

- **The token** (`GenerationJobTokens`) is signed with the form links' installation key, under a
  purpose of its own, over the request, the person's user id and an expiry (the form's default wait
  plus a day). A form link code or session is never accepted as one.
- **Every job route** answers 404, without saying why, unless the token is valid, unexpired, names
  the signed-in person, and names a job of this tenant and template.
- **With a form**, the form's return URL is the job's page, token included. That URL is kept
  with the form and shows up in the browser history; the token is of no use to anyone else.

## Session Management

Sessions are stored in PostgreSQL using Spring Session JDBC, enabling:

- **Session persistence**: Sessions survive server restarts
- **Horizontal scaling**: Multiple app instances share sessions

### How It Works

1. User authenticates (form login or OAuth2)
2. Session is created and stored in `spring_session` table
3. `JSESSIONID` cookie is sent to the browser
4. Any app instance can read the session from the database

### Session Tables

Created by Flyway migration `V10__create_spring_session_tables.sql`:

- `spring_session` - Session metadata (ID, expiry, principal name)
- `spring_session_attributes` - Serialized session data (authentication objects)

## Architecture

### Module Responsibilities

```
┌─────────────────────────────────────────────────────────────┐
│                    apps/epistola                             │
│  ┌─────────────────┐  ┌──────────────────────────────────┐  │
│  │  SecurityConfig │  │  LocalUserDetailsService         │  │
│  │  SecurityFilter │  │  OAuth2UserProvisioningService   │  │
│  │  AuthRoutes     │  │  AuthProperties                  │  │
│  │  SafetyValidator│  │                                  │  │
│  └─────────────────┘  └──────────────────────────────────┘  │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                  modules/epistola-core                       │
│  ┌─────────────────┐  ┌──────────────────────────────────┐  │
│  │ SecurityContext │  │  User, UserId                    │  │
│  │ EpistolaPrincipal│  │  CreateUser, GetUserByExternalId │  │
│  └─────────────────┘  └──────────────────────────────────┘  │
└─────────────────────────────────────────────────────────────┘
```

- **apps/epistola**: HTTP/Spring Security concerns (filters, OAuth2, form login, safety validation)
- **epistola-core**: Domain model and business logic (User, SecurityContext)

### SecurityContext

Access the authenticated user in business logic via `SecurityContext`:

```kotlin
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.currentUser
import app.epistola.suite.security.currentUserId

// In a command/query handler
class MyHandler {
    fun handle() {
        // Get current user (throws if not authenticated)
        val user = currentUser()

        // Get just the user ID (for audit fields)
        val userId = currentUserId()

        // Check tenant access
        if (!user.hasAccessToTenant(tenantId)) {
            throw AccessDeniedException("No access to tenant")
        }
    }
}
```

The `SecurityContext` uses `ScopedValue` for virtual thread compatibility, matching the `MediatorContext` pattern.

### SecurityFilter

The `SecurityFilter` bridges Spring Security and `SecurityContext`:

1. Extracts authentication from Spring Security's `SecurityContextHolder`
2. Converts to `EpistolaPrincipal`
3. Binds to `SecurityContext` for the duration of the request

## User Model

### Database Schema

```sql
-- Users table
CREATE TABLE users (
    id UUID PRIMARY KEY,
    external_id VARCHAR(255) NOT NULL,  -- OAuth2 "sub" claim
    email VARCHAR(320) NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    provider VARCHAR(50) NOT NULL,       -- KEYCLOAK, LOCAL, GENERIC_OIDC
    enabled BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    last_login_at TIMESTAMP WITH TIME ZONE
);

-- Tenant memberships (many-to-many)
CREATE TABLE tenant_memberships (
    user_id UUID REFERENCES users(id),
    tenant_key VARCHAR(63) REFERENCES tenants(id),
    joined_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (user_id, tenant_key)
);
```

### EpistolaPrincipal

The authenticated user representation used throughout the application:

```kotlin
data class EpistolaPrincipal(
    val userId: UserId,
    val externalId: String,
    val email: String,
    val displayName: String,
    val tenantMemberships: Set<TenantId>,
    val currentTenantId: TenantId?,
)
```

## API Key Authentication

API key authentication allows machine-to-machine access to the REST API without a browser login. Every key belongs to an **application** — a calling system in one tenant — and acts with that application's roles (least privilege) — see [`authorization.md`](authorization.md#api-keys-are-least-privilege) and [ADR 0054](adr/0054-applications-credentials-and-grants.md).

### Applications

Applications are managed per tenant under **Operations → Applications** (`/tenants/{tenantId}/applications`):

- **Create an application:** name it, pick its **roles** (`content-viewer` is the default, administration is never pre-selected, and only roles you hold yourself are offered), and choose whether it **sees every document of the tenant**. Leave that off for an integration.
- **Create a key** on the application's page: name it and optionally set an expiration date. The key acts with the application's roles. The plaintext key is shown **exactly once** — store it immediately.
- **Rotate** by creating the new key before revoking the old: ownership of documents stays with the application, and so does its collect position — the new key carries on where the old one stopped.
- **Edit** an application's name, description and roles from its page. Every key acts with the new roles at once; you can add only roles you hold yourself, and remove any. Its keys and documents are untouched.
- **Narrow** an application from its page: switch it to its own documents only.
- **Give it the unattributed documents** — the tenant's documents that record no application (see below). One application per tenant owns them; giving them to another takes them from it.
- **Delete** an application once all its keys are revoked. Its documents stay, reachable only by callers that see every document.

`/tenants/{tenantId}/api-keys` redirects to the applications page.

### Which documents a caller sees

Every generation request records the application of the key that submitted it, and the document and
the collect result copy it. A caller whose application does **not** see every document is shown only
its own: the collect feed, job listing and status, cancelling, document listing, download and delete.
Another application's document is a 404, as another tenant's is. These callers see every document of
the tenant: an application marked so, a person signed in to the UI, a bearer token and the demo shared
secret.

Documents that record no application — requested before applications existed, or by a caller without
one, such as a bearer token — are **unattributed**. Besides the callers above, they are seen by the
one application of the tenant chosen as their owner.

Collect cursors belong to the application: all its keys read and acknowledge one position, so two
systems must be two applications, not two keys of one.

On the upgrade to applications, every key that was not revoked became an application of its own,
named after the key and with the key's id, with its roles, **seeing every document** — so integrations
keep working as before until an administrator narrows them, and each key's collect position became
its application's. In a tenant with a single key, that key's application owns the unattributed
documents; with several, an administrator chooses the owner.

Keys are **non-personal accounts (NPAs)** — the key itself becomes the actor identity for audit trails.

### Using an API Key

Include the key in every REST API request via the `Authorization` header:

```bash
curl -H "Authorization: ApiKey epk_abc123..." https://epistola.example.com/api/... -H "Accept: application/vnd.epistola.v2+json"
```

This is the only way to send an API key: since 2.0 the `X-API-Key` header is not
read, and the `epistola.auth.api-key.header-name` setting is gone.

### Key Format

- Prefix: `epk_`
- Total length: ~47 characters
- Stored as SHA-256 hash (plaintext never persisted)
- Display prefix in UI: `epk_ABC12345...` (first 8 chars after prefix)

### Expiration & Revocation

- **Expiration:** Optionally set at creation. Expired keys return 401.
- **Revocation:** Deleting a key immediately invalidates it. Disabled keys also return 401.
- **Last-used tracking:** Updated asynchronously on each authentication.

### How It Works

```
Client                    ApiKeyAuthenticationFilter            Database
  │                              │                                │
  │  Authorization: ApiKey epk_...                               │
  │ ─────────────────────────►   │                                │
  │                              │  SHA-256(key)                  │
  │                              │  LookupApiKeyByHash(hash)      │
  │                              │ ───────────────────────────►   │
  │                              │  ◄───────────────────────────  │
  │                              │                                │
  │                              │  ├─ Not found    → 401         │
  │                              │  ├─ Expired      → 401         │
  │                              │  ├─ Disabled     → 401         │
  │                              │  └─ Valid        → proceed     │
  │                              │                                │
  │  ◄─────────────────────────  │                                │
```

The filter is registered in the `/api/**` security chain. Unlike session-based auth, API key requests are **stateless** — every request is validated independently.

### Demo Shared Secret

**Demo profile only.** A single credential that authenticates **every** `/api/**` endpoint against
**every** tenant with **every** permission — a deliberate, total bypass of the tenant and permission
model, so that the demo website can call Epistola on behalf of a visitor whose tenant was created
moments earlier at login and has no API key of its own.

```bash
# >= 32 characters. Deployments supply their own through the environment and never commit it.
# Running the demo app locally (`local,demo`) already has a fixed placeholder — see
# `apps/epistola-demo/src/main/resources/application-demo.yaml`.
export EPISTOLA_DEMO_SHAREDSECRET=$(openssl rand -hex 32)

curl -H "Authorization: ApiKey $EPISTOLA_DEMO_SHAREDSECRET" \
  https://demo.epistola.app/api/tenants/any-tenant/templates
```

It rides the existing `Authorization: ApiKey` scheme, so callers and SDKs need no new code path.
Requests that do not carry it are unaffected: a real `epk_…` key, a bearer token or no credential at
all is answered by `ApiKeyAuthenticationFilter` exactly as before.

What confines it:

| Guard    | Behaviour                                                                                                                           |
| -------- | ----------------------------------------------------------------------------------------------------------------------------------- |
| Profile  | Wired only under the `demo` profile — **not** the `epistola.demo.enabled` property, which `local` sets too.                         |
| Startup  | A secret configured in any other profile **fails the boot** (`DemoSharedSecretSafetyValidator`) rather than being silently ignored. |
| Length   | At least 32 characters, or the boot fails. It is an unauthenticated-guessable bearer credential with no rate limit in front of it.  |
| Optional | With no secret configured, the demo profile starts exactly as before and the feature does not exist.                                |

Requests are counted on `epistola.api.auth.attempts{result="demo_shared_secret"}`, and writes are
attributed to a `Demo Shared Secret` service account rather than to a real user.

Two things it deliberately does **not** do, because it is not bound to a tenant
(`currentTenantId` is null):

- `/api/mcp` — MCP tools take their tenant from the credential, so they cannot be used with it.
- The partition block of `POST /api/ping` is omitted. `ClientIdentityFilter` also still requires
  `X-EP-Node-Id` on `/api/ping` and the collect endpoint, as it does for any caller.

See [ADR 0019](adr/0019-demo-api-shared-secret.md).

### When to Use

API key auth is intended for:

- External system integrations (CI/CD, ETL pipelines, etc.)
- MCP (Model Context Protocol) clients
- Any application that needs to call the REST API without a user session

For interactive browser usage, use form login or OAuth2/OIDC instead.

## Testing

### Integration Tests

Tests run with the `test` profile which permits all requests:

```kotlin
@SpringBootTest
@ActiveProfiles("test")
class MyTest {
    // No authentication required
}
```

### Testing with Authentication Context

For tests that need an authenticated user:

```kotlin
class MyHandlerTest : BaseIntegrationTest() {

    @Test
    fun `my test`() {
        withAuthentication {
            // SecurityContext.current() returns test user
            val result = handler.handle(command)
        }
    }
}
```

## Troubleshooting

### App Fails to Start with "No authentication mechanism configured"

No `UserDetailsService` or `ClientRegistrationRepository` bean was found. Either:

- Activate a profile with form login: `--spring.profiles.active=local` or `localauth`
- Configure OAuth2 registrations: use `keycloak` profile

### App Fails to Start with "Cannot combine 'local' or 'localauth' profile with 'prod'"

In-memory users must not be used in production. Remove the `local`/`localauth` profile from your production configuration.

### Session Lost After Restart

1. Check that `spring_session` tables exist in the database
2. Verify `EpistolaPrincipal` and related classes implement `Serializable`
3. Check for serialization errors in logs

### OAuth2 Login Fails

A login that fails after the provider redirected back (the token exchange, the JWKS, the UserInfo
response, ID-token validation or provisioning) shows "Sign-in failed" on the login page, and logs one
WARN line from `SsoLoginFailureHandler` at the default log level:

```text
SSO login failed after the identity provider redirected back error=invalid_user_info_response exception=OAuth2AuthenticationException reason="…"
```

`error` is the OAuth2 error code and `reason` its description, cut off at 300 characters. Neither the
token nor the provider's response body is logged. With several replicas, the line is on the one that
handled the callback. Then:

1. Verify Keycloak is running and accessible
2. Check client ID and secret are correct
3. Verify redirect URI matches exactly
4. Check Keycloak logs for authentication errors

### "No authenticated user in current scope"

This error means code is trying to access `SecurityContext.current()` outside of an authenticated request:

- In HTTP requests: Ensure `SecurityFilter` is running
- In background tasks: Use `SecurityContext.runWithPrincipal()` to set context
- In tests: Use the `withAuthentication { }` helper

### API Key Requests Return 401

1. Verify the key is included as `Authorization: ApiKey <key>`; an `X-API-Key` header is not read since 2.0
2. Check that the key has not expired
3. Confirm the key was not revoked (check the API keys list in the UI)
4. Ensure the request path starts with `/api` — API key auth only applies to the API security chain
