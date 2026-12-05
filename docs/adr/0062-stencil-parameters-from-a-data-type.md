# ADR 0062: Stencil parameters from a data type

- **Status:** Proposed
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
- When an instance is expanded, the stencil's schema is set on it as the transient prop
  `parameterSchemaSnapshot`. That one prop is what **Define parameters…** edits and **Save
  Stencil** writes back, and also what everything that uses parameters reads: the schema provider
  that hands it to validation and rendering, the fit check against the template, the editor's
  scope and binding dialogs (`getNodeParameterSchema`).
- A template binds each parameter to an expression (`parameterBindings`, one entry per parameter),
  in **Configure parameters…**.

Four things stand in the way:

1. **One prop for two meanings.** With a reference in it, the stored schema and the parameters it
   stands for differ, and every reader of the snapshot would have to resolve it.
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

### 2. Two snapshots on an expanded instance

`parameterSchemaSnapshot` keeps one meaning: the stored schema, what **Define parameters…** edits and
**Save Stencil** writes. A second transient prop, `parameterFieldsSnapshot`, holds the stencil's
parameters: the field view of the resolved schema (ADR 0061), a flat object schema without any
reference. The server sets both when it expands an instance, resolving in the stencil's own version;
the editor resolves again with the TypeScript resolver when **Define parameters…** changes the
schema. Every reader of parameters reads the fields snapshot: the schema provider for validation and
rendering, the fit check, the binding dialog and the editor's scope. Every template write drops both,
as it drops the snapshot today.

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
- The stencil schema provider, `StencilInstances` (expansion and fit), the binding dialog, the
  parameter panel and `getNodeParameterSchema` read `parameterFieldsSnapshot`.
- The parameter panel gets a data type picker; the binding dialog gets "Bind from a field".
- `ParameterScope` treats a null value as absent for a parameter that may be null.
- Built as its own pull request, after data types themselves.

## References

- [`docs/stencil-parameters.md`](../stencil-parameters.md), sections 2 (document model), 3
  (validation) and 6 (changing a stencil's parameters).
- Contract ADR 0009 parts 3b (field view) and 7.
