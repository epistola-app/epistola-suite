// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.validation

import app.epistola.suite.templates.model.DataExample
import tools.jackson.databind.node.ObjectNode

/*
 * The validator's tests use self-contained schemas, which include no data type: resolved, such a
 * schema is itself in both forms (app.epistola.suite.datatypes.DataContractResolver), so these
 * stand in for resolving it. A schema with an `epistola:dataType` reference goes through the
 * resolver, as in DataTypeContractsTest.
 */

internal fun ObjectNode.selfContained(): ResolvedContract {
    require(!toString().contains("epistola:dataType/")) { "a schema including a data type must be resolved" }
    return ResolvedContract(BundledSchema(this), FieldView(this))
}

internal fun JsonSchemaValidator.validate(schema: ObjectNode, data: ObjectNode) = validate(schema.selfContained().schema, data)

internal fun JsonSchemaValidator.validateDetailed(schema: ObjectNode, data: ObjectNode) = validateDetailed(schema.selfContained().schema, data)

internal fun JsonSchemaValidator.applyDefaults(schema: ObjectNode, data: ObjectNode) = applyDefaults(schema.selfContained().fields, data)

internal fun JsonSchemaValidator.validateExamples(schema: ObjectNode, examples: List<DataExample>) = validateExamples(schema.selfContained(), examples)

internal fun JsonSchemaValidator.analyzeCompatibility(schema: ObjectNode, examples: List<DataExample>) = analyzeCompatibility(schema.selfContained(), examples)

internal fun TemplateDataAnalyzer.analyze(contract: ObjectNode, data: ObjectNode, referencedPaths: Set<String>) = analyze(contract.selfContained(), data, referencedPaths)

/** A self-contained contract written as plain maps, as its field view. */
internal fun Map<String, Any?>.selfContainedFields(): FieldView = tools.jackson.databind.json.JsonMapper.builder().build().valueToTree<ObjectNode>(this).selfContained().fields
