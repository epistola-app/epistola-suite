# ADR 0063: Editing a stencil's parameters on the stencil

- **Status:** Proposed
- **Date:** 2026-12-07
- **Deciders:** Epistola team
- **Tags:** stencils, parameters, data-contracts, editor, htmx
- **Related:** [ADR 0002](0002-stencil-parameters.md) (stencil parameters);
  [ADR 0015](0015-iframe-embedding-bridge.md) (`frame-ancestors`);
  [ADR 0062](0062-stencil-parameters-from-a-data-type.md) (stencil parameters from a data type),
  whose section 2 this revises; contract ADR 0012 (a stencil's parameters follow the data contract
  rules); [`docs/stencil-parameters.md`](../stencil-parameters.md)

## Context

A stencil's parameters are defined in the template editor, on one of its instances. **Define
parameters…** opens a panel of its own that edits the schema, the edit is held with the instance
being edited (`holdSchema`), and **Save Stencil** writes it with the stencil's content
(`stencil-actions.ts`). The stencil page only shows the stored schema, as JSON.

Three things changed:

1. **Parameters follow the data contract rules** (contract ADR 0012). A parameter may be an object,
   a list of objects or a data type, and the schema is checked as a template's contract is. The
   contract editor (`EpistolaSchemaEditor`) already edits such schemas, including "based on a data
   type" (a reference at the root) and defaults. A second editor with fewer powers would have to
   catch up with it.
2. **Parameters belong to the stencil, not to an instance.** Every template that uses the stencil
   sees a change to them, and a change can break those templates. Editing them in one template, and
   holding the edit with that template's instance until the stencil is saved, hides that.
3. **ADR 0062 section 2 needed the stored schema and the resolved parameters kept apart** while
   editing in place. The held schema was its answer, and it makes the editor carry two forms of one
   schema.

The commands are ready for a different split: `UpdateStencil` changes the parameter schema on its
own, against an expected revision, and REST and MCP write it that way already.

## Considered options

- **A. Keep editing on the instance** (today), with the contract editor replacing the panel. The
  parameters still belong to one template's working state until the stencil is saved, and the
  editor keeps holding a schema beside the instance.
- **B. Open the stencil page in a dialog, in an iframe.** One editor and one save, but the page sends
  `frame-ancestors 'none'` (ADR 0015) and would need its own origin allowed, and the two frames
  would have to talk to each other to refresh the instance after saving.
- **C. A parameters fragment on the stencil page, which the template editor loads into a dialog
  with htmx.** One editor, one save path, no iframe, and the dialog follows the existing pattern:
  server-rendered markup with JSON islands, mounted by a static script on `htmx:load`.

## Decision

Option C.

### 1. Parameters are edited on the stencil page

The stencil page gets a **Parameters** section that mounts the contract editor in its parameters
mode:

- **No examples.** A parameter's default is what rendering uses for an unbound parameter, and the
  editor already edits defaults.
- **The root is an object**, as for a contract. "Based on a data type" stores a reference at the
  root (ADR 0062 section 1).
- **The parameter name rules on top**: the editor refuses a name that breaks the rule or uses a
  reserved name, for the parameters only and not for an object parameter's own properties
  (contract ADR 0012).
- **Breaking changes warned before saving**, measured against the stencil in its catalog's last
  release, as the contract editor warns for a contract. The warning names the templates of the
  catalog whose instances would no longer fit (ADR 0002, ADR 0062 section 5).

Saving dispatches `UpdateStencil` with the parameter schema alone and the revision the page was
rendered from, through a UI route. Content and metadata are not touched. A stencil in a released
version, or one the user may not edit, shows the editor read-only.

### 2. The template editor opens the same fragment in a dialog

**Define parameters…** opens a dialog and loads the stencil page's parameters fragment into it with
htmx, for the stencil the instance names in its own catalog (contract ADR 0006: lexical scope).
The dialog's markup is the page's markup: one handler, one template, one script. After a save, the
fragment fires an event. The template editor then refetches the stencil and refreshes its instances
of it (`refreshInstance`), so their parameter snapshot holds the new resolved parameters (ADR 0062
section 2). Bindings are kept; one that names a parameter that no longer exists is reported as now.

### 3. Save Stencil saves content

**Save Stencil** writes the stencil's content and no longer its parameter schema. The held schema
goes, and the instance's snapshot keeps one meaning, the resolved parameters. This replaces the
part of ADR 0062 section 2 that kept the stored schema in the editor's working copy.

A stencil created in place and not saved yet has nothing to load. Until its first save, **Define
parameters…** mounts the same contract editor in the dialog with an in-memory save, and that first
save writes the schema with the new stencil. After it, the stencil's own fragment takes over.

### 4. Binding object parameters

**Configure parameters…** offers, for an object or list parameter, the template's fields of a
fitting shape, as it offers primitive fields for a primitive parameter. One binding fills an object
parameter. "Bind from a field" (ADR 0062 section 4) stays for a data type at the root, whose
parameters are each bound on their own.

## Consequences

- One editor for data contracts, data types and stencil parameters. Its parameters mode adds only
  the name rules and drops examples.
- A stencil's parameters change in one place, with the warning, on the page where the stencil lives.
  The template editor reaches that place through a dialog instead of a panel of its own.
- `holdSchema` and the parameter panel go. The template editor's save no longer sends a schema.
- No CSP change and no new frame: the fragment uses the JSON-island pattern of the data type page.
- REST and MCP do not change: they already write the parameter schema with `UpdateStencil`.
- The rules depend on contract 2.2 (contract ADR 0012). The suite's `ParameterSchemaValidator`
  follows the contract's.

## References

- [`docs/stencil-parameters.md`](../stencil-parameters.md), sections 2 (document model) and 6
  (changing a stencil's parameters).
- Contract ADR 0009 part 7, contract ADR 0012.
