// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.stencils

import app.epistola.catalog.schema.SchemaReferences
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.datatypes.DataContractResolver
import app.epistola.suite.templates.validation.ParameterSchemaValidator
import org.jdbi.v3.core.Handle
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode

/**
 * Judges a stencil's parameter schema as it is saved in version [ContentVersion] (ADR 0062 sections 1
 * and 3): what a data contract is refused for (a data type that is not there, a schema on the web),
 * then the parameter subset on what the schema's parameters are, its field view, so a data type at
 * its root or as one parameter's type is judged as the parameters it resolves to.
 */
@Component
class StencilParameterSchemaCheck(
    private val contracts: DataContractResolver,
    private val validator: ParameterSchemaValidator,
) {
    /** @throws app.epistola.suite.validation.ValidationException at the first thing wrong with [schema] */
    fun requireValid(handle: Handle, at: ContentVersion, schema: JsonNode?) {
        if (schema !is ObjectNode) return validator.validate(schema)
        contracts.requireValid(handle, at, schema, FIELD)
        val parameters = contracts.fields(handle, at, schema).node
        validator.validate(parameters, FIELD, dataTypeOf = fromRootDataType(schema))
    }

    /**
     * Which data type a parameter comes from: one the schema does not declare itself is a property of
     * the data type at its root, when it has one.
     */
    private fun fromRootDataType(schema: ObjectNode): (String) -> String? {
        val root = schema.get("\$ref")?.takeIf { it.isString }?.asString()
            ?.takeIf { it.startsWith(SchemaReferences.DATA_TYPE_PREFIX) }
            ?.removePrefix(SchemaReferences.DATA_TYPE_PREFIX)
            ?: return { null }
        val own = schema.get("properties")?.takeIf { it.isObject }?.properties()?.map { it.key }?.toSet().orEmpty()
        return { name -> root.takeUnless { name in own } }
    }

    private companion object {
        const val FIELD = "parameterSchema"
    }
}
