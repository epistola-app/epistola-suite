# ADR 0065: Who wrote a reply, and where

- **Status:** Proposed
- **Date:** 2026-12-20
- **Deciders:** Epistola team
- **Tags:** support, protocol, partners, privacy
- **Related:** [ADR 0053](0053-support-connections-and-support-requests.md) (support connections and support requests),
  [`docs/support-protocol.md`](../support-protocol.md) (the wire protocol),
  [`docs/support-partners.md`](../support-partners.md) (the same protocol for a partner's desk)

## Context

A support request is a conversation, and today the protocol knows two sides of it by direction alone:
what the installation sends was written in the installation, by its people; what comes back in the changes
feed (`MESSAGE` with a `REPLY`) was written by the support connection's staff. The suite shows the
latter as the connection's reply ("Epistola support").

That stops being true once the connection's party talks to the same customer outside the suite. At
Epistola a request read through Connect becomes a ticket in HQ, and the customer sees that ticket on
Epistola's website as well, where they can answer it; they may also answer by email, or call. A partner's
desk is in the same position with its own portal and phone line. Such an answer belongs in the
conversation the installation shows, or the suite and the portal tell two different stories; but sent as a
`REPLY` today it would appear as the support party's own answer, with the customer's name on it.

Two things are mixed up in "who wrote it":

- **Who** the author is: somebody of the support party, or somebody of the customer.
- **Where** it was written: in the installation, on the support party's desk, on its portal, in an email,
  on the phone.

And the protocol has no way to say **which person** wrote a reply that did not come from the installation:
`authorRef` is the installation's own pseudonym (`p-…`, an HMAC under a secret only the installation
holds), which no other system can produce.

## Decision drivers

- An installation must never show a customer's words as the support party's, nor the other way round.
- Suites and services are upgraded independently ("Adding, retiring and granting services"): every
  combination of an older and a newer side keeps working, and shows nothing wrong.
- Names and addresses of the installation's people stay in the installation; a support party shares no
  more of its own customers' identities than the conversation needs.
- Works for any support connection, Epistola's or a partner's.

## Options considered

1. **A new message kind for the customer's messages** (`CUSTOMER` beside `REPLY`). Older suites skip a
   kind they do not know, so nothing wrong is shown; but "a reply" is what it is, and the kind would have to
   say both who and where.
2. **`REPLY` with who wrote it (`from`) and where (`via`), handed only to an installation that says it
   understands them (chosen).** One kind for every reply, the two facts kept apart, and an older suite is
   simply not given what it would misread.
3. **`REPLY` as it is, the customer's name in `authorName`.** Works today, with every suite, and shows the
   customer's words as the support party's.

## Decision

### 1. A reply says who wrote it and where

A `REPLY`, in both directions, may carry:

- **`from`**: `SUPPORT` (somebody of the support party) or `CUSTOMER` (somebody of the customer).
- **`via`**: where it was written, outside the installation: `DESK` (the support party's own system, its
  backoffice or ticketing), `PORTAL` (the support party's website or portal), `EMAIL`, `PHONE` (written
  down by somebody who took the call).

Left out, each means what a reply means today: a reply in the changes feed is `from: SUPPORT`,
`via: DESK`; a reply the installation sends was written in the installation by one of its people. So every
reply stored or sent before this ADR reads the same after it.

### 2. A reply names its author by a reference whose issuer is plain

`authorRef` stays the installation's person reference (`p-` and 16 hex digits) for a person of the
installation. A reply written elsewhere may carry an `authorRef` **issued by the sender**, written
`<issuer>:<reference>`, with `issuer` the sender's own short name (`epistola`, or a partner's) and
`reference` at most 64 characters of `[a-z0-9-]`. The colon keeps the two kinds apart: a reference without
one is the installation's own, one with one never is.

- The sender issues a pseudonym, never its own record id: stable for one person towards one installation,
  different for every installation, so two installations cannot match their customers' people. HQ makes it
  as the installation makes its own, an HMAC under a secret only HQ holds (of the installation and the
  person). Rotating that secret starts new references; old messages keep theirs.
- When the sender knows the person's own reference in that installation for certain (the person wrote from
  the installation before, and the sender's record of them says so), it MAY send that reference, without an
  issuer; the installation then shows the reply as its own person's.
- A reference is evidence of who wrote, never an identity: the installation groups and shows replies by it,
  and never grants anything because of it.

`authorName` goes with every reply from elsewhere; `authorEmail` only when the customer made it visible to
the support party for this purpose. The existing limits hold.

### 3. A suite says what it understands; a service hands only that

`POST {requests}/changes` takes `accepts`, a list of names of what the installation understands in a
change, besides what every version does. This ADR adds the first: `customer-replies` (`from`, `via` and an
issued `authorRef` on a `REPLY`).

- A service hands a `REPLY` with `from: CUSTOMER` only to an installation whose last call accepted
  `customer-replies`; to any other it hands nothing in its place (the change is skipped for it, and
  acknowledged with the rest). An older suite is never shown a customer's words as the support party's.
- Unknown names are harmless on both sides, as with scopes: a service ignores a name it does not know, and
  a suite newer than its service simply never receives a customer's reply.
- An installation that starts accepting `customer-replies` later is not handed the ones it was not given
  before. The support party keeps them; the installation's conversation starts carrying them from then on.

### 4. What the installation does with them

- It stores `from`, `via` and the reference with the reply, and shows a customer's reply as the
  customer's: the name, "via the support portal" (or email, phone), never under the support party's name.
- A reply from elsewhere is passed on to the request's other connections (ADR 0053 §1) with its `from`,
  `via` and reference, as any reply is passed on.
- A reply written in the installation is sent as today; it carries neither field.

## Schema

`support_request_messages` gains `author_from` (`SUPPORT`, `CUSTOMER`; null for a message written here, or one
from a connection before this ADR, which is the connection's), `author_via` (null, or one of §1's) and
`author_ref` (the issued reference, or the installation's own), all nullable, so every stored message keeps
its meaning. A message from a connection is still marked by `from_connection`: that says how it arrived,
`author_from` who wrote it.

## Consequences

- **Good:** an installation shows one conversation with the support party's, whoever wrote where, and never
  the wrong author; partners get the same for their portals and phone lines.
- **Good:** no new message kind; the two facts are separate, and a later `via` (a chat) is one more value.
- **Cost:** three parts move: the protocol here first, then the service (Connect: `reply.post` takes the
  fields from HQ, stores them, filters the changes feed by `accepts`), then the suite. Until a suite
  accepts `customer-replies`, its people do not see what the customer wrote elsewhere.
- **Cost:** a support party issues and keeps a pseudonym secret per installation, and must be able to
  rotate it.
- **Risk:** a sender that sends the installation's own reference for the wrong person makes a reply look
  like another user's; §2 allows it only when the sender knows it for certain.

## Rollout

1. This ADR and the protocol (`docs/support-protocol.md`, `docs/support-partners.md`).
2. Epistola Connect: takes `from`, `via`, `authorRef` with HQ's reply, keeps them, hands a customer's reply
   only to an installation that accepts `customer-replies`.
3. The suite: sends `accepts`, stores and shows the fields, passes them on.
4. HQ: sends a customer's message on a Suite ticket that did not come from the Suite, with `from: CUSTOMER`,
   its `via` and its issued reference (HQ's ADR `20261220-show-customers-their-tickets-on-the-website.md`,
   decision 7).
