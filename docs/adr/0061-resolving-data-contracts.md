# ADR 0061: Resolving data contracts

- **Status:** Proposed
- **Date:** 2026-12-05
- **Deciders:** Epistola team
- **Tags:** data-contracts, catalog, generation, editor, caching
- **Related:** contract ADR 0009 (data types, included in data contracts by reference);
  [ADR 0038](0038-catalogs-in-2-0.md) (content-addressed storage, `DraftReferenceGuard`);
  [ADR 0039](0039-catalog-knows-no-content-type.md) (`ResourceType`);
  [ADR 0062](0062-stencil-parameters-from-a-data-type.md) (stencil parameters from a data type);
  [`docs/data-contracts.md`](../data-contracts.md)

## Context

Contract ADR 0009 adds data types: catalog resources holding one reusable JSON Schema, which a
template's data contract (`dataModel`), a stencil's `parameterSchema` and another data type include
with `"$ref": "epistola:dataType/address"` or `"epistola:dataType/common/address"`. Such a reference
is lexical: the same URI means a different schema in every catalog and every version, resolved
through the version that holds it and the releases its declarations pin.

The suite reads a contract in two ways today, and neither follows a reference:

- **Validating** with networknt (`JsonSchemaValidator`): generation (`GenerationService`,
  `DocumentGenerationExecutor`), previews (`PreviewDocument`, `PreviewVariant`,
  `ReleasePreviewResolver`, `DraftDocumentRenderer`), data examples (`UpdateDataExample`,
  `MarkVariantReady`), `AnalyzeTemplateData` and the REST `validateTemplateData`. The validator has
  one application-wide registry, preloaded with the two rich-text schemas, and compiles the
  contract again on every call.
- **Listing fields** by walking `properties` and `items`: filling defaults (`applyDefaults`),
  interactive forms (`FormDefinition`, `BoundDataContract`), stencil fit and binding types
  (`StencilFitCheck`, `BindingTypes`, `ReleaseStencilCheck`), the contract tab
  (`SchemaFieldView`), quality checks, and in the editor expression completion
  (`schema-navigator.ts`), binding compatibility and the visual contract editor. Only
  `SchemaCompatibilityChecker` follows local references and merges a reference's siblings (#1559).

A stored contract with an `epistola:` reference breaks both. networknt finds no schema with that id
and throws `SchemaException`: a probe with an `http` reference showed the same, accepted when saved
and thrown when data is validated, which is how such a contract fails generation today. The visual
editor treats a reference it does not know as unresolved and opens the whole contract read-only as
JSON.

Two facts help. A release never changes, and neither do the releases it pins, so a template's
resolved contract in a release never changes either. And storage is content-addressed
(`resource_contents.content_hash`), so what a data type holds has a hash. The generation hot path
must not slow down, and a preview must stay under a second.

## Considered options

### Where resolution happens, and what is kept

- **A. Resolve on every use.** Simple, nothing stored. Every preview and every generated document
  pays for reading the data types, bundling and compiling.
- **B. Store each template's bundled contract with its release.** The hot path reads one stored
  schema. But every bundle copies each data type it reaches, so a data type included by 200
  templates is stored and compiled 200 times, and drafts still need another path.
- **C. Content-addressed resolution.** Resolving rewrites each reference to an id made from the
  hash of what it resolves to. One registry loads such ids, so each distinct schema is compiled
  once, however many contracts and releases include it. A release records which hash each of its
  contracts resolved to; a draft computes it.
- **D. A registry keyed by the `epistola:` URI.** Impossible: the URI is lexical, so one id would
  have to mean several schemas.

### How a reader is kept from reading the stored form

- **Convention and review.** A new reader would pass every test without references and fail on
  the first contract with one.
- **A guard test** listing who may read the stored form.
- **Types**, so that validation cannot be handed a stored contract at all.

### Where the editor resolves

- **On the server, per edit.** A round trip on every change to the contract.
- **In the browser**, with the data types the contract can reach sent along, and the contract
  module's TypeScript resolver.

## Decision

### 1. Three forms of a contract, as types

- The **stored** contract, as written, references included: what the contract editor edits, what
  saving, export and the REST and MCP authoring operations read and write. It stays plain JSON.
- A **`BundledSchema`**: the resolved contract, self-contained, what validation takes.
  `JsonSchemaValidator.validate` accepts only a `BundledSchema`, so validating against a stored
  contract does not compile.
- A **`FieldView`**: the contract's fields as contract ADR 0009 part 3b defines them (references
  followed, siblings merged), what everything that lists fields takes.

Data examples get the same split (contract ADR 0009 part 1a). A **stored example** may hold
`$epistolaExample` references to a data type's examples; a **`ResolvedExample`** is plain data, each
reference replaced by the data it names. Validation, previews and marking ready take only a
`ResolvedExample`.

A guard test names the files that may read the stored `dataModel`, `parameterSchema` and data
examples: the
stores, export and import, the contract editor's routes and the authoring mappers of REST and MCP.
A new reader fails the build until it is listed or reads a resolved form. In the editor, branded
TypeScript types do the same: the engine takes a resolved contract, and only the contract editor
holds the stored one.

### 2. One resolver for contracts and examples

`ResolveDataContract(at, template)`, and the same for a stencil's parameter schema, resolves
through the contract module's resolver, so Suite, Exchange and the editor read a contract alike. It
resolves in the version that holds the contract (a draft or a release): a reference without an
alias in that same version, one with an alias through the version's declarations
(`resolve_catalog_alias`) in the release they pin. A data type's own references resolve in its own
catalog's version (contract ADR 0009 part 4). A reference that resolves to nothing, an external
URL, a fragment or a cycle is a finding, never an exception. Examples resolve the same way: each
`$epistolaExample` reference through the data type it names, to that example's resolved data.

A contract may be exactly one data type (`{ "$ref": "epistola:dataType/case-data" }`). The rule that
a contract's root is an object (`JsonSchemaValidator.requiresObjectAtRoot`, which follows only `#/`
references today) is then judged on the resolved form: the data type must be an object.

### 3. Content-addressed resolution (option C)

- **Ids from content.** A data type resolves to its schema with its own references already
  rewritten, and its id is `epistola-content:sha256:<hash>` of that, in canonical JSON. A resolved
  contract is the stored one with each `epistola:` reference rewritten to such an id, and has a hash
  of its own. Cycles are refused, so the rewriting ends.
- **One registry.** The application-wide networknt registry gets a loader for `epistola-content:`
  ids, reading resolved schemas from a tenant's store. A bounded cache (Caffeine, by weight) keeps
  compiled schemas by hash. A data type included by 200 templates is compiled once, and an
  unchanged contract across ten releases keeps its hash and its compiled schema. Contracts without
  data types gain as well: today each call compiles them again.
- **Releases record their hashes.** Releasing records, for each template's contract and each
  stencil's parameter schema, the hash it resolved to, and stores the resolved schemas by hash.
  Generation reads the hash, takes the compiled schema from the cache, and validates: no
  resolution on the hot path.
- **Drafts compute theirs.** A draft's references are mapped to the current content of what they
  name through the reference index, which is a few reads; the cache does the rest. Nothing needs
  invalidating: a changed data type has a new hash.
- **Derived, never the source.** What is stored is rebuilt when missing, and records the version of
  the resolver that made it, so a fix to resolution makes it again. The catalog archive keeps
  references (contract ADR 0009 part 8). The bundled document callers get from
  `getTemplateDataContract` is built from the same resolved schemas, with the contract's naming
  rules; the internal ids never leave the suite.

A parity test validates the same data against the internal form and the contract's bundled form,
so the two never disagree.

### 4. Saving checks what it can

Saving a contract, a parameter schema or a data type refuses an external URL and a fragment
(contract ADR 0009 part 3), and validates the data examples against the resolved form in the
draft. A reference is in the reference index (`ResourceType.references`), so `DraftReferenceGuard`
refuses a reference to a data type that is not there when it is new, and keeps one that already
dangled; deleting a data type still in use is refused, as deleting anything in use is (ADR 0038).
An example's `$epistolaExample` reference is indexed too, by its data type; removing or renaming an
example of a data type that another resource of the draft takes a value from is refused by reading
the examples of those resources (`DataTypeExampleUse`). No
schema may use `$epistolaExample`, as a property name or in a `const`, `enum`, `default` or
`examples` value (contract ADR 0009 part 1a).

### 5. The browser gets what it resolves

The contract editor receives the stored contract and the data types it can reach: those in its own
draft and in the releases its declarations pin, each with its reference, name and schema. It
resolves them with the contract module's TypeScript resolver, so the fields, the example checks
and the field-type list follow every edit without a round trip. The template editor does not edit
the contract and receives its field view, resolved on the server, for completion and binding
checks. A data type changed elsewhere meanwhile leaves the open editor a stale copy until it
reloads, as for the contract itself; saving checks again on the server.

What the contract editor shows:

- **A field of a data type** shows the data type's fields read-only, with a link to open the data
  type; keywords beside the reference are kept, as other keywords the editor does not edit are.
- **A contract that is exactly one data type** shows the data type's fields the same way at the
  root, and lets the author add fields of the contract's own beside it. The editor stores it as an
  `allOf` of the reference beside those fields, in 2020-12 as contract ADR 0009 part 2 requires of
  a schema including a data type, formats checked there; an `allOf` is judged whole in any version.
  A reference at the root,
  alone or with keywords beside it, is read the same way. Such a contract cannot reject the fields
  it does not name, which would reject the data type's.
- **In the example form**, a value taken from a data type's example shows which one ("Utrecht ·
  example of address"), offers that data type's other examples, and offers to detach it: its
  resolved data is copied into its place, to be edited as the template's own. For a contract that
  is one data type, the example list offers that data type's examples as whole examples.

### 6. Changing a data type shows its impact first

While a data type is edited, and again when it is saved, the editor shows what the change reaches
in the same draft: each contract and parameter schema that includes it, directly or through
another data type, with whether its resolved form now refuses data it accepted
(`SchemaCompatibilityChecker`, as `CheckDataContractChange` uses it for a contract) and which of
its data examples become invalid. Other catalogs that pin
a release holding the data type are listed as getting the change when they move their pin; they are
not judged. Saving a breaking change asks for confirmation, as saving a contract does.

### 7. Releasing judges resolved contracts

A `ReleaseCheck` (`ReleaseDataTypeCheck`) runs the contract validator over the draft's contracts,
parameter schemas, data types and their examples with the data types of the releases it pins
(contract ADR 0009 part 6), which the validator does not have when it judges the content on its own.
`ResourceType.changes(old, new)` gets a context that resolves references on both sides, so a
template's, a stencil's and a data type's change is judged on its resolved form, in one place: a
catalog that uses only a data type including the one that changed is told too.

That form (`JudgedSchemas`) is the field view of the bundled schema, not of the stored one. A field view
follows a data type where a field is, and leaves its reference where a schema is only a possibility
(`anyOf`, `oneOf`, `not`) or has no field of its own (`patternProperties`); from the bundle those references point into the
schema itself, where the comparison follows them.

### 8. Older versions do not know data types

_Corrected 2026-12-29: this section said an older version refuses a catalog version holding a data
type. It does not; it leaves the data type out._

A version that predates data types runs on their schema, so the migration is rollback-compatible. What
it does with the content is another matter. `VersionResourceReader` there reads only the resource
types it knows, so a data type is in none of its change lists or exports; its resource graph does not
expect one, so the catalog pages of a tenant fail once the next version of one of its catalogs holds one. `ReleaseResourceStore` deletes from a
release it cuts what that content does not name: the release lacks the data type, and nothing says so.
The next version keeps its row; a parallel draft becomes the release, and loses it. Only a contract or a stencil that
includes a data type is refused, when it is saved, its data is validated or its catalog is released.
So a rollback is for shortly after the upgrade, before data types
are used; [`upgrades.md`](../upgrades.md#rolling-back-to-22) says what a later one costs and how to
recover, and the changelog points there. The migration stays declared `true`: `false` would refuse a
rollback in the first days too, and to installations that never create a data type.

The window of a rolling upgrade is accepted: data types exist only once authors create them. Holding
generation jobs for workers that can process them would only protect later upgrades, since the claim
query of a running version takes every pending job; it is left for when it is needed.

## Consequences

- Every reader listed in "Context" moves to a `BundledSchema` or a `FieldView`; the guard test holds
  that.
- New tables for resolved schemas by hash and for the hash each release's contracts resolved to:
  forward, additive migrations, rollback-compatible because older versions never read them.
- The compiled-schema cache is bounded by weight, as every cache is.
- A preview is measured before and after, to stay under a second.
- The contract editor and the template editor take new inputs (section 5), and a data type editor
  gets an impact panel (section 6).
- `ResourceType.changes` changes its signature for every type.

## References

- Contract ADR 0009, parts 3b (field view), 4 (resolution), 6 (release checks) and 8 (bundling).
- [`docs/resource-reference-graph.md`](../resource-reference-graph.md) and `DraftReferenceGuard`.
- `SchemaCompatibilityChecker` (#1559), whose reading of references the field view generalises.
