# ADR 0062: Stencil parameters from a data type

- **Status:** Proposed; sections 2 and 3 revised (see the addendum)
- **Date:** 2026-12-05
- **Deciders:** Epistola team
- **Tags:** stencils, parameters, data-contracts, editor
- **Related:** [ADR 0002](0002-stencil-parameters.md) (stencil parameters);
  [ADR 0061](0061-resolving-data-contracts.md) (resolving data contracts); contract ADR 0006
  (stencil instances by reference, lexical scope) and ADR 0009 part 7 (stencil parameters can come
  from a data type); [`docs/stencil-parameters.md`](../stencil-parameters.md)

## Context

Authors asked to use a defined structure for a stencil's parameters instead of defining them by
hand. Contract ADR 0009 part 7 allows it in two places: a `parameterSchema` that is
`{ "$ref": "epistola:dataType/address" }` at its root, whose properties then are the stencil's
parameters, and a single parameter whose type is a primitive data type (`currency`).

How parameters work today ([`docs/stencil-parameters.md`](../stencil-parameters.md)):

- A stencil's `parameterSchema` is a flat object of primitives and arrays of primitives
  (`ParameterSchemaValidator`, delegating to the contract's).
- A template stores an instance by reference: `stencilKey`, `catalogKey` and its bindings. When
  the template is read, each instance is expanded: on the server by `StencilInstances.expand`, in
  the editor by `refreshInstance` after it fetched the stencil. Expanding finds the stencil in its
  own catalog version, inlines its content, and sets the stencil's schema on the node as the
  transient prop `parameterSchemaSnapshot`. Saving the template collapses the instance again and
  drops the prop (`TRANSIENT_PROPS`), so it is never stored.
- Everything that uses parameters reads that prop: the schema provider that hands it to validation
  and rendering (`StencilNodeParameterSchemaProviderConfig`), the fit check during expansion, the
  editor's scope and binding dialogs (`getNodeParameterSchema`).
- Editing a stencil in place starts with a working copy fetched from the stencil
  (`startEditing`). **Define parameters…** nevertheless writes the new schema onto the prop, and
  **Save Stencil** reads it back from there (`stencil-actions.ts`).
- A template binds each parameter to an expression (`parameterBindings`, one entry per parameter),
  in **Configure parameters…**.

Four things stand in the way:

1. **One prop for two meanings.** The prop is both what the parameters are and the schema being
   edited. With a reference in the schema, the two differ, and every reader of the prop would have
   to resolve it.
2. **Scope.** A stencil's reference resolves in the stencil's own catalog version: its draft while
   it is edited in place, otherwise the release its catalog pins. Resolving it in the template's
   catalog would be wrong (contract ADR 0006: lexical scope).
3. **The parameter subset is narrower than what data types hold.** The contract's
   `ParameterSchemaValidator` accepts only a single `type` string and the formats `date` and
   `date-time`. A data type written for a contract often has a field that may be null
   (`"type": ["string", "null"]`, which the visual contract editor offers since #1559) or another
   format (`email`, `uuid`). Such a data type could not be used for parameters at all.
4. **Binding is the tedious part.** A stencil with eight address parameters needs eight bindings,
   while the template usually has the address in one field.

## Considered options

### Using the data type

- **A. Copy on pick.** Picking a data type copies its properties into `parameterSchema`. Nothing
  changes in the model, and nothing stays linked: a correction to the data type never reaches the
  stencil.
- **B. A reference at the root**, as contract ADR 0009 part 7 allows, resolved wherever the
  parameters are read.

### Binding

- **C. A binding for the whole object**: a new instance prop (`"bindAll": "billingAddress"`) that
  the renderer expands. It needs a new member in the template document and in every renderer, and
  overriding one parameter of it is awkward.
- **D. One binding per parameter, as today, with the editor writing them**: a "bind from a field"
  action fills every binding from one field of the template's contract.

### Where the stored schema and the parameters live

- **G. Two props on an expanded instance**: the stored schema, edited and saved as now, and a second
  transient prop with the resolved parameters, which every reader moves to.
- **H. The prop holds only the resolved parameters**, and editing keeps the stored schema in the
  working copy it already fetches. No new prop, and the prop keeps one meaning.

### The parameter subset

- **E. Keep it.** Only flat data types without null or other formats can be parameters.
- **F. Widen it in the contract, keeping the shape.** Still an object of primitives and arrays of
  primitives; a type may also allow null, any string format is accepted, and value rules (`enum`,
  `pattern`, lengths, bounds) are kept.

## Decision

### 1. A data type at the root of the parameters (option B)

**Define parameters…** offers "Parameters from a data type" above the list: a data type of the
stencil's own catalog, or of a catalog it declares. The stored schema becomes
`{ "$ref": "epistola:dataType/address" }`. The panel lists the data type's parameters read-only,
with a link to open the data type, and the stencil can add parameters of its own beside them, which
are stored as siblings of the reference (`properties`, `required`). A single parameter may take a
primitive data type as its type, from the same type list the contract editor offers.

### 2. The snapshot holds the parameters; editing holds the schema (option H)

`parameterSchemaSnapshot` holds only what the stencil's parameters are: the field view of its
resolved schema (ADR 0061), a flat object schema without any reference. Expanding resolves it where
it finds the stencil, so in the stencil's own version: on the server in `StencilInstances.expand`,
and in the editor from the stencil it fetched, whose response carries the resolved parameters beside
the stored schema. Every reader keeps reading the prop as it does now, and every template write
still drops it.

The stored schema lives in the working copy that `startEditing` fetches. **Define parameters…**
edits the working copy's schema; after each change the editor resolves it with the TypeScript
resolver, against the data types the stencil can reach (sent with the stencil), and refreshes the
snapshot of the instances being edited. **Save Stencil** writes the working copy's schema, never the
snapshot.

The generation module does not change: `ParameterScope` gets a flat object schema, as now, and never
sees a reference.

### 3. Widen the parameter subset in the contract (option F)

The shape stays: an object whose properties are primitives or arrays of primitives, with the
parameter name rules. Within it, contract ADR 0009 part 7 is extended so that:

- a type may allow null (`["string", "null"]`), and a parameter that may be null is absent from
  `params` when its value is null, as a parameter without a value is;
- any string format is accepted, as it is in a contract;
- value rules (`enum`, `const`, `pattern`, `minLength`, `maxLength`, `minimum`, `maximum`, …) are
  kept. Rendering does not enforce them: the template's data is validated by the template's
  contract, and a parameter must not fail a document its template accepted. The fit check reports a
  binding whose value is certain and breaks a rule, as it reports a certain type mismatch now.

A data type whose property names break the parameter name rule (`Street`, `post-code`) or use a
reserved name cannot be used at the root; the finding names the data type and the property.

### 4. Binding stays per parameter; the editor fills it (option D)

`parameterBindings` does not change, so neither does the template document. **Configure
parameters…** offers "Bind from a field" when the template's contract has a field that fits: one
whose resolved type is the same data type (the same catalog and key, whatever alias each side uses),
or, failing that, one whose fields cover the parameters by name and type. It writes one binding per
parameter (`postalCode: "billingAddress.postalCode"`), relative to a loop item inside a loop, and
each of them can then be changed on its own. A parameter added to the data type later is unbound
until it is bound; the dialog marks the parameters a fitting field could fill.

Two sides of a diamond (contract ADR 0009 part 4) may hold different versions of one data type; they
are then not the same data type, and the action falls back to fitting by name and type.

### 5. A changed data type changes the stencil's parameters

The rules of ADR 0002 apply to the resolved parameters, as if the stencil's schema had changed: a new
required parameter without a default blocks marking ready and releasing every template that does not
bind it; a removed or renamed one leaves a binding that is reported as a probable rename; a changed
type is checked where the binding's type is certain. A stencil's change is judged on its resolved
parameters when releasing (contract ADR 0009 part 6), and the impact panel of a data type
(ADR 0061, section 6) lists the stencils it reaches and the templates whose instances would no longer
fit.

### 6. References in parameters move like the others

Relocating or reorganising a stencil (ADR 0042) re-points the references in its `parameterSchema`
through `repoint`, as for a contract: a reference without an alias becomes one with the alias of the
data type's catalog when the stencil moves out of it, and the dependency is declared.

## Consequences

- A contract change: contract ADR 0009 part 7 and the contract's `ParameterSchemaValidator` widen
  the subset (section 3), in contract 2.2 with the rest of data types.
- Expansion, on the server and in the editor, puts the resolved parameters in
  `parameterSchemaSnapshot`; the stencil response carries them beside the stored schema, with the
  data types the stencil can reach. Its readers do not change.
- **Define parameters…** and **Save Stencil** work on the working copy's schema instead of the
  snapshot.
- The parameter panel gets a data type picker; the binding dialog gets "Bind from a field".
- `ParameterScope` treats a null value as absent for a parameter that may be null.
- Built as its own pull request, after data types themselves.

## Addendum (7 December 2026)

Two decisions taken since revise this ADR without rewriting it:

- **Section 3 is replaced by contract ADR 0012**: a stencil's parameter schema follows the data
  contract rules, so a parameter may also be an object, a list of objects or a data type, and the
  shape this section kept is gone. The parameter name rules still apply, to the parameters only, and
  a default validates against its parameter's schema. As a result, a data type whose own property
  names break the name rule can be one parameter, though not the root.
- **Section 2's editing half is replaced by [ADR 0063](0063-editing-a-stencils-parameters-on-the-stencil.md)**:
  a stencil's parameters are edited and saved on the stencil, in the contract editor, which the
  template editor opens in a dialog. **Save Stencil** no longer writes the schema, and nothing holds
  it in the editor's working copy. The snapshot half stands: `parameterSchemaSnapshot` holds the
  resolved parameters.

Section 1's picker becomes the contract editor's "based on a data type". Section 4's "Bind from a
field" narrows to a data type at the root, since an object parameter is bound with one expression
(ADR 0063 section 4).

## References

- [`docs/stencil-parameters.md`](../stencil-parameters.md), sections 2 (document model), 3
  (validation) and 6 (changing a stencil's parameters).
- Contract ADR 0009 parts 3b (field view) and 7.
