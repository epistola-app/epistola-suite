// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.validation

import tools.jackson.databind.node.ObjectNode

/**
 * A data contract resolved, self-contained: every data type it includes copied in and each reference
 * rewritten to it (contract ADR 0009 part 8). What validation takes, so that validating against a
 * stored contract, whose `epistola:dataType` references a validator cannot follow, does not compile
 * (ADR 0061 section 1). [checkFormats] says whether values must match each `format`, in any dialect:
 * as the template's setting has it, its contract's dialect deciding when it has none, and always
 * where a data type is involved (part 2); false leaves formats notes, draft 7 included.
 * [fieldView] is the same contract as [FieldView] reads it, for the check JSON Schema cannot make:
 * the placeholders of supplied rich text against the contract's fields (ADR 0059), which bundling
 * hides by rewriting each built-in schema's identifier.
 */
class BundledSchema internal constructor(
    val node: ObjectNode,
    val checkFormats: Boolean = false,
    val fieldView: ObjectNode = node,
)

/**
 * A data contract's fields as contract ADR 0009 part 3b reads them: references followed, the
 * keywords beside a reference merged in. What everything that lists or fills fields takes.
 */
@JvmInline
value class FieldView internal constructor(val node: ObjectNode)

/**
 * A data contract in the two forms it is used in, made only by
 * [app.epistola.suite.datatypes.DataContractResolver]: [schema] to validate data, [fields] to list
 * and fill its fields.
 */
class ResolvedContract internal constructor(
    val schema: BundledSchema,
    val fields: FieldView,
)
