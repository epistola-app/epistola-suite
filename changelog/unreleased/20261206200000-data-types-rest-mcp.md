---
type: feat
scopes: [rest-api, mcp, data-contracts]
issues: [838]
title: Data types, a template's bundled data contract and its format checks are on the REST API and over MCP.
---

The REST API manages a release's data types: list (searched and by tag), create, read, change on
its revision, delete (refused with 409 while something includes it), mark ready, and list what
includes one, each use marked `narrowed` when keywords beside its reference add to the data type
there. A refused schema or example names why in the error's `code`
(`catalog-schema-reference-external`, `catalog-data-type-cycle`, …). `getTemplateDataContract` answers a template's data contract as one self-contained JSON
Schema, `application/schema+json`, each data type it reaches copied into `$defs`, for validators
and code generators. Templates carry `checkFormats` on create, update and read. MCP has the same:
`list_data_types`, `get_data_type`, `list_data_type_usages`, `create_data_type`,
`update_data_type`, `mark_data_type_ready` and `get_bundled_data_contract`, and
`update_data_contract` takes `checkFormats`. On every surface a data type's description holds at
most 1000 characters and its tags at most 20 of 50, and its name and tags refuse `<`, `>` and
control characters, as a stencil's do. Needs contract 2.2.
