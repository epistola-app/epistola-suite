// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.validation

import app.epistola.catalog.validation.TemplateValidationCodes
import app.epistola.catalog.validation.TemplateValidationFinding
import app.epistola.catalog.validation.ValidationSeverity
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import app.epistola.catalog.validation.ParameterSchemaValidator as PortableParameterSchemaValidator

/**
 * Suite presentation adapter for portable parameter-schema validation.
 *
 * Suite accepts Jackson tree input at its command boundary. The tree is reduced
 * to the portable map representation and validated through the catalog contract;
 * the first deterministic finding is mapped back to Suite's existing exception.
 */
@Component
class ParameterSchemaValidator {
    private val objectMapper = ObjectMapper()

    /**
     * @param dataTypeOf the data type a parameter comes from, by its name, or null when the schema
     *   declares it itself; a finding about a parameter's name then says which data type to change.
     */
    fun validate(
        schema: JsonNode?,
        fieldPrefix: String = "parameterSchema",
        dataTypeOf: (String) -> String? = { null },
    ) {
        if (schema == null || schema.isNull) return
        if (!schema.isObject) {
            throw ValidationException(
                fieldPrefix,
                "parameter schema must be a JSON object",
                ValidationCode.PARAMETER_SCHEMA_INVALID_TYPE,
            )
        }

        @Suppress("UNCHECKED_CAST")
        val portable = objectMapper.convertValue(schema, Map::class.java) as Map<String, Any?>
        val finding = PortableParameterSchemaValidator.validate(portable)
            .findings
            .filter { it.severity == ValidationSeverity.ERROR && it.code in PARAMETER_CODES }
            .minWithOrNull(compareBy({ PARAMETER_CODE_PRIORITY.indexOf(it.code) }, { it.path }))
        if (finding != null) throw finding.asSuiteException(fieldPrefix, dataTypeOf)
    }

    private fun TemplateValidationFinding.asSuiteException(fieldPrefix: String, dataTypeOf: (String) -> String?): ValidationException {
        val relative = path.removePrefix("$SCHEMA_PATH.")
        val dataType = if (code in NAME_CODES) NAMED.find(message)?.groupValues?.get(1)?.let(dataTypeOf) else null
        return ValidationException(
            field = if (relative == path) fieldPrefix else "$fieldPrefix.$relative",
            message = legacyMessage(relative) + (dataType?.let { ": it is a property of data type '$it'" } ?: ""),
            code = ValidationCode.entries.firstOrNull { it.wire == code } ?: ValidationCode.GENERIC,
        )
    }

    private fun TemplateValidationFinding.legacyMessage(relative: String): String = when {
        code == TemplateValidationCodes.PARAMETER_SCHEMA_INVALID_TYPE && relative == "required" ->
            "'required' must be an array"

        code == TemplateValidationCodes.PARAMETER_SCHEMA_INVALID_TYPE && relative == "properties" ->
            "'properties' must be an object"

        else -> message
    }

    companion object {
        private const val SCHEMA_PATH = "parameterSchema"
        private val PARAMETER_CODE_PRIORITY = listOf(
            TemplateValidationCodes.PARAMETER_SCHEMA_INVALID_TYPE,
            TemplateValidationCodes.PARAMETER_REQUIRED_UNKNOWN,
            TemplateValidationCodes.PARAMETER_NAME_INVALID,
            TemplateValidationCodes.PARAMETER_NAME_RESERVED,
            TemplateValidationCodes.PARAMETER_TYPE_UNSUPPORTED,
            TemplateValidationCodes.PARAMETER_DEFAULT_TYPE_MISMATCH,
        )
        private val PARAMETER_CODES = PARAMETER_CODE_PRIORITY.toSet()
        private val NAME_CODES = setOf(TemplateValidationCodes.PARAMETER_NAME_INVALID, TemplateValidationCodes.PARAMETER_NAME_RESERVED)

        /** The parameter a name finding is about, as the portable validator quotes it. */
        private val NAMED = Regex("^parameter name '([^']*)'")
    }
}
