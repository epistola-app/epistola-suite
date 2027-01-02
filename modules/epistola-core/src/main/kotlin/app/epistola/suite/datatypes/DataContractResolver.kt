// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.schema.DataContracts
import app.epistola.catalog.schema.DataTypeScope
import app.epistola.catalog.schema.SchemaFinding
import app.epistola.catalog.schema.SchemaReferences
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.types.SchemaResolution
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.model.assignDataExampleKeys
import app.epistola.suite.templates.validation.BundledSchema
import app.epistola.suite.templates.validation.FieldView
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.templates.validation.ResolvedContract
import app.epistola.suite.templates.validation.ValidationError
import app.epistola.suite.validation.SchemaExpansion
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * Resolves a stored data contract or parameter schema into the forms it is used in (ADR 0061
 * sections 1 and 2), through the contract module, so the suite, Exchange and the editor read a
 * contract alike: each data type it includes is looked up in the version [ContentVersion] that holds
 * the contract, one of another catalog in the release that version's declarations pin.
 *
 * A contract that includes no data type is used as it is stored, read nowhere: every contract written
 * before data types existed costs what it cost before.
 */
@Component
class DataContractResolver(
    private val jdbi: Jdbi,
    private val scopes: DataTypeScopes,
    private val objectMapper: ObjectMapper,
    private val exampleUse: DataTypeExampleUse,
) : SchemaResolution {
    override fun fieldsIn(at: ContentVersion): (Map<String, Any?>) -> Map<String, Any?> = { schema -> jdbi.withHandle<Map<String, Any?>, Exception> { judged(it, at, schema) } }

    /**
     * [stored] resolved in version [at], reading on [handle]. [checkFormats] is its template's setting
     * (null when it has none): whether values must match each `format` follows from it, from the
     * contract's dialect when it is null, and always holds where a data type is involved
     * (contract ADR 0009 part 2, `DataContracts.checksFormats`).
     */
    fun resolve(handle: Handle, at: ContentVersion, stored: ObjectNode, checkFormats: Boolean?): ContractResolution = if (includesDataType(stored)) {
        bundle(handle, at, stored)
    } else {
        ContractResolution.Resolved(ResolvedContract(BundledSchema(stored, checkFormats = DataContracts.checksFormats(checkFormats, asMap(stored))), FieldView(stored)))
    }

    @Suppress("UNCHECKED_CAST")
    private fun asMap(stored: ObjectNode) = objectMapper.convertValue(stored, Map::class.java) as Map<String, Any?>

    /**
     * [stored]'s fields in version [at] (contract ADR 0009 part 3b): what lists or types its fields.
     * Never refused: a reference that cannot be followed stays a reference, which names no field, so
     * what reads the fields is not certain there and says nothing. So do all of them in a contract that
     * becomes too large when they are followed ([SchemaExpansion]).
     */
    fun fields(handle: Handle, at: ContentVersion, stored: ObjectNode): FieldView {
        if (!includesDataType(stored)) return FieldView(stored)
        @Suppress("UNCHECKED_CAST")
        val schema = objectMapper.convertValue(stored, Map::class.java) as Map<String, Any?>
        return FieldView(objectMapper.valueToTree(viewed(schema, scopes.of(handle, at))))
    }

    /**
     * A stored schema's fields (contract ADR 0009 part 3b) in the version [at] gives, a schema without
     * data type references: for a stencil's parameter schema its parameters, which an expanded instance carries (ADR 0062 section 2).
     * [stored] itself when it includes no data type, reading nothing; also when [at] finds no
     * version, where nothing could be followed, and when it becomes too large ([SchemaExpansion]).
     */
    fun fieldsOf(at: (Handle) -> ContentVersion?, stored: Map<String, Any?>?): Map<String, Any?>? {
        if (stored == null || !DataContracts.includesDataType(stored)) return stored
        return jdbi.withHandle<Map<String, Any?>, Exception> { handle ->
            at(handle)?.let { viewed(stored, scopes.of(handle, it)) } ?: stored
        }
    }

    /** [fieldsOf] on an open [handle]. */
    fun fieldsOf(handle: Handle, at: ContentVersion, stored: Map<String, Any?>?): Map<String, Any?>? = if (stored == null || !DataContracts.includesDataType(stored)) stored else viewed(stored, scopes.of(handle, at))

    /**
     * [stored] in version [at] as a change to it is judged ([JudgedSchemas]): its fields, and every
     * other place it includes a data type at. [stored] itself when it includes none, reading nothing.
     */
    fun judged(handle: Handle, at: ContentVersion, stored: Map<String, Any?>): Map<String, Any?> {
        if (!DataContracts.includesDataType(stored)) return stored
        val scope = scopes.of(handle, at)
        return JudgedSchemas.of(stored, scope) ?: viewed(stored, scope)
    }

    /** [schema]'s field view, or [schema] itself when that would be too large to build. */
    private fun viewed(schema: Map<String, Any?>, scope: DataTypeScope): Map<String, Any?> = if (SchemaExpansion.fits(schema, scope)) DataContracts.fieldView(schema, scope) else schema

    /**
     * Refuses [stored], a contract or parameter schema being saved in version [at], for what the
     * contract module refuses in one (contract ADR 0009, ADR 0061 section 4): a reference to a schema
     * on the web, a fragment into a data type, a reference that is none, a cycle, the example keyword
     * in the schema, a data type that is not there or an alias not declared; and for becoming too large
     * when its references are followed ([SchemaExpansion]), as releasing it would.
     *
     * @throws ValidationException at the first such place, with the contract's code
     */
    fun requireValid(handle: Handle, at: ContentVersion, stored: ObjectNode, field: String = "dataModel") {
        @Suppress("UNCHECKED_CAST")
        val schema = objectMapper.convertValue(stored, Map::class.java) as Map<String, Any?>
        val scope = scopes.of(handle, at)
        val finding = DataContracts.check(schema, scope).firstOrNull() ?: tooLarge(schema, scope) ?: return
        throw ValidationException(
            field = "$field${finding.pointer}",
            message = finding.message,
            code = ValidationCode.entries.firstOrNull { it.wire == finding.code } ?: ValidationCode.GENERIC,
        )
    }

    /**
     * [examples] (a template's data examples, as stored) with each example reference replaced by the
     * data of the data type example it names (contract ADR 0009 part 1a), resolved in version [at].
     * An example that does not resolve keeps what did, and its reasons are in
     * [ResolvedExamples.errors]; examples that would become too large together ([SchemaExpansion]) are
     * not resolved. Examples without a reference are returned as they are, reading nothing. When they
     * are about to be saved, [saving], what they take stays there until they are ([DataTypeExampleUse.holdTaken]).
     */
    fun resolveExamples(handle: Handle, at: ContentVersion, examples: List<DataExample>, saving: Boolean = false): ResolvedExamples {
        val keyed = assignDataExampleKeys(examples)
        if (keyed.none { includesExampleReference(it.data) }) return ResolvedExamples(keyed, emptyMap())
        val stored = keyed.map { objectMapper.convertValue(it.data, Any::class.java) }
        if (saving) exampleUse.holdTaken(handle, at, stored)
        val scope = scopes.of(handle, at)
        val errors = mutableMapOf<String, List<ValidationError>>()
        if (!SchemaExpansion.examplesFit(stored, scope)) {
            return ResolvedExamples(keyed, keyed.filter { includesExampleReference(it.data) }.associate { checkNotNull(it.key) to listOf(ValidationError(SchemaExpansion.EXAMPLE_REFUSAL, "")) })
        }
        val resolved = keyed.zip(stored) { example, taken ->
            if (!includesExampleReference(example.data)) return@zip example
            val key = checkNotNull(example.key)
            val resolution = DataContracts.resolveExample(taken, scope)
            // Located by JSON Pointer, as the validator locates what is wrong with data; "" is the whole example.
            val reasons = resolution.findings.map { ValidationError(it.message, it.pointer) } +
                resolution.unavailable.map { ValidationError("the content of $it is not at hand", "") }
            val data = objectMapper.valueToTree<JsonNode>(resolution.data) as? ObjectNode
            when {
                data == null -> {
                    errors[key] = reasons + ValidationError("an example's data is an object, and the example it takes is not", "")
                    example
                }

                else -> {
                    if (reasons.isNotEmpty()) errors[key] = reasons
                    example.copy(data = data)
                }
            }
        }
        return ResolvedExamples(resolved, errors)
    }

    /** Whether [node], a data example's data, takes a value from a data type's example anywhere. */
    fun includesExampleReference(node: JsonNode): Boolean = when {
        node.isObject -> node.has(SchemaReferences.EXAMPLE_KEYWORD) || node.properties().any { (_, value) -> includesExampleReference(value) }
        node.isArray -> node.any(::includesExampleReference)
        else -> false
    }

    private fun bundle(handle: Handle, at: ContentVersion, stored: ObjectNode): ContractResolution {
        @Suppress("UNCHECKED_CAST")
        val schema = objectMapper.convertValue(stored, Map::class.java) as Map<String, Any?>
        val scope = scopes.of(handle, at)
        tooLarge(schema, scope)?.let { return ContractResolution.Unresolved(listOf(it), emptyList()) }
        val bundled = DataContracts.bundle(schema, scope)
        val result = bundled.schema ?: return ContractResolution.Unresolved(bundled.findings, bundled.unavailable)
        return ContractResolution.Resolved(
            ResolvedContract(
                // A data type is checked with its formats (contract ADR 0009 part 2).
                BundledSchema(objectMapper.valueToTree(result), checkFormats = true),
                FieldView(objectMapper.valueToTree(DataContracts.fieldView(schema, scope))),
            ),
        )
    }

    private fun tooLarge(schema: Map<String, Any?>, scope: DataTypeScope): SchemaFinding? = if (SchemaExpansion.fits(schema, scope)) null else SchemaFinding(ValidationCode.DATA_CONTRACT_SCHEMA_INVALID.wire, "", SchemaExpansion.SCHEMA_REFUSAL)

    private fun includesDataType(node: JsonNode): Boolean = when {
        node.isObject -> node.properties().any { (name, value) ->
            (name == "\$ref" && value.isString && value.asString().startsWith(SchemaReferences.DATA_TYPE_PREFIX)) || includesDataType(value)
        }

        node.isArray -> node.any(::includesDataType)

        else -> false
    }
}

/**
 * A template's data examples resolved: [examples] in their resolved form, as far as each resolved,
 * and by example key why one did not ([errors]).
 */
data class ResolvedExamples(
    val examples: List<DataExample>,
    val errors: Map<String, List<ValidationError>>,
) {
    /** By example key, what is wrong with each example: its references, else what [contract] says of its data, when there is one. */
    fun validate(validator: JsonSchemaValidator, contract: ResolvedContract?): Map<String, List<ValidationError>> = if (contract == null) errors else errors + validator.validateExamples(contract, examples.filter { it.key !in errors })
}

/** What resolving a contract gives: the contract, or why it cannot be used. */
sealed interface ContractResolution {
    data class Resolved(val contract: ResolvedContract) : ContractResolution

    /**
     * The contract names what cannot be resolved: [findings] (a data type that is not there, a
     * cycle), or [unavailable], references whose catalog's content is not at hand (a pinned release
     * whose content was not kept).
     */
    data class Unresolved(val findings: List<SchemaFinding>, val unavailable: List<String>) : ContractResolution

    /** The resolved contract. @throws ValidationException naming the first reason it cannot be used. */
    fun orThrow(): ResolvedContract = when (this) {
        is Resolved -> contract

        is Unresolved -> throw findings.firstOrNull()?.let { finding ->
            ValidationException(
                field = "dataModel${finding.pointer}",
                message = "The data contract cannot be resolved: ${finding.message}",
                code = ValidationCode.entries.firstOrNull { it.wire == finding.code } ?: ValidationCode.GENERIC,
            )
        } ?: ValidationException(
            field = "dataModel",
            message = "The data contract cannot be resolved: the content of ${unavailable.joinToString(", ")} is not at hand",
        )
    }
}
