// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.validation

import app.epistola.suite.templates.contracts.schemaType
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.model.assignDataExampleKeys
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import com.networknt.schema.InputFormat
import com.networknt.schema.InvalidSchemaRefException
import com.networknt.schema.Schema
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SchemaRegistryConfig
import com.networknt.schema.SpecificationVersion
import com.networknt.schema.path.NodePath
import com.networknt.schema.path.PathType
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode
import java.util.regex.PatternSyntaxException

/**
 * Validates JSON data against JSON Schema definitions, using networknt/json-schema-validator.
 *
 * 2020-12 is the *default* dialect — it applies only to a schema that omits `$schema`. Contracts
 * authored in the data-contract editor declare `$schema: draft-07` (see `schemaUtils.ts`) and are
 * therefore evaluated as draft-07, so keyword support differs from 2020-12 for those: notably
 * `unevaluatedProperties` does not exist, and `$ref` siblings are ignored. Formats are the
 * exception: whether they are checked is [BundledSchema.checkFormats], never the dialect.
 */
@Component
class JsonSchemaValidator(
    private val objectMapper: ObjectMapper,
) {
    private val schemaRegistry = registry(formatAssertions = null)

    /** The same, asserting formats: where a contract's formats are checked (contract ADR 0009 part 2). */
    private val formatCheckingRegistry = registry(formatAssertions = true)

    /** The same, formats as notes in every dialect, draft 7 included: where they are not. */
    private val formatIgnoringRegistry = registry(formatAssertions = false)

    /** [formatAssertions] null leaves formats as each dialect has them: a note in 2020-12. */
    private fun registry(formatAssertions: Boolean?) = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12) { builder ->
        // Contract regexes are author-supplied: evaluate them with a step budget.
        val config = SchemaRegistryConfig.builder().regularExpressionFactory(BoundedRegularExpressionFactory())
        if (formatAssertions != null) config.formatAssertionsEnabled(formatAssertions)
        builder.schemas(loadPreloadedSchemas()).schemaRegistryConfig(config.build())
    }

    private fun registryFor(schema: BundledSchema) = if (schema.checkFormats) formatCheckingRegistry else formatIgnoringRegistry

    private fun loadPreloadedSchemas(): Map<String, String> = RefTypeRegistry.preloadedSchemaResources()
        .associate { (iri, resourcePath) ->
            val body = JsonSchemaValidator::class.java.getResource(resourcePath)
                ?.readText(Charsets.UTF_8)
                ?: error("Failed to load preloaded JSON Schema from classpath: $resourcePath")
            iri to body
        }

    /**
     * Validates that a JSON string is a valid JSON Schema.
     *
     * @param schemaJson The JSON Schema as a string
     * @return ValidationResult containing either success or error message
     */
    fun validateSchema(schemaJson: String): SchemaValidationResult {
        // First check if it's valid JSON
        try {
            objectMapper.readTree(schemaJson)
        } catch (e: Exception) {
            return SchemaValidationResult.Invalid("Invalid JSON: the input is not valid JSON syntax")
        }

        // Then try to parse it as a JSON Schema
        return try {
            schemaRegistry.getSchema(schemaJson)
            SchemaValidationResult.Valid
        } catch (e: Exception) {
            SchemaValidationResult.Invalid("Invalid JSON Schema: ${e.message}")
        }
    }

    /**
     * Validates the JSON Schema profile used by Epistola data contracts.
     *
     * JSON Schema's open vocabulary makes any JSON object (including an object
     * containing only unknown keywords) a technically valid schema. A data
     * contract is narrower: its root must guarantee object-shaped example data.
     */
    fun validateDataContractSchema(schema: ObjectNode): SchemaValidationResult {
        // Before compiling the schema, which fails on the same pattern with Java's message and no field.
        findInvalidPattern(schema, "$")?.let { return SchemaValidationResult.Invalid(it) }

        val syntaxResult = validateSchema(objectMapper.writeValueAsString(schema))
        if (syntaxResult is SchemaValidationResult.Invalid) return syntaxResult

        if (!requiresObjectAtRoot(schema, schema, emptySet())) {
            return SchemaValidationResult.Invalid(
                "A data contract JSON Schema must require an object at its root",
            )
        }

        val negativeItemsBound = findNegativeItemsBound(schema, "$")
        if (negativeItemsBound != null) {
            val (path, keyword) = negativeItemsBound
            return SchemaValidationResult.Invalid(
                "Property \"$path\" has a negative \"$keyword\"",
            )
        }

        val invalidItemsRangePath = findInvalidItemsRange(schema, "$")
        if (invalidItemsRangePath != null) {
            return SchemaValidationResult.Invalid(
                "Property \"$invalidItemsRangePath\" has \"maxItems\" less than \"minItems\"",
            )
        }

        val compiledSchema = schemaRegistry.getSchema(objectMapper.writeValueAsString(relaxDateTimeForValidation(schema)))
        val invalidDefault = RegexBudget.run {
            findInvalidDefault(schema, "$", NodePath(PathType.JSON_POINTER), compiledSchema)
        }
        if (invalidDefault != null) {
            val (path, message) = invalidDefault
            return SchemaValidationResult.Invalid(
                "Property \"$path\" has an invalid \"default\" value: $message",
            )
        }

        return SchemaValidationResult.Valid
    }

    /**
     * Finds the first schema location whose `default` doesn't conform to the
     * schema at that location, the same way [validate] checks real data.
     *
     * The default is validated against [compiledSchema] — the whole contract —
     * at [pointer], not against its subschema compiled on its own: a local
     * `$ref` only resolves against the contract root, and the root's declared
     * `$schema` dialect only applies there. A location whose `$ref` does not
     * resolve is skipped; the contract may still be saved with it, and data
     * validation reports it.
     */
    private fun findInvalidDefault(
        schema: ObjectNode,
        path: String,
        pointer: NodePath,
        compiledSchema: Schema,
    ): Pair<String, String>? {
        schema.get("default")?.let { default ->
            val errors = try {
                compiledSchema.getSubSchema(pointer).validate(default)
            } catch (_: InvalidSchemaRefException) {
                emptyList()
            } catch (e: RegexBudgetExceededException) {
                return path to e.message!!
            }
            if (errors.isNotEmpty()) {
                return path to errors.joinToString("; ") { it.message }
            }
        }

        recurseIntoPropertiesAndItems(schema, path, pointer) { node, nodePath, nodePointer ->
            findInvalidDefault(node, nodePath, nodePointer, compiledSchema)
        }?.let { return it }

        for (keyword in listOf("allOf", "oneOf", "anyOf")) {
            val members = schema.get(keyword) as? ArrayNode ?: continue
            for ((index, member) in members.withIndex()) {
                if (member is ObjectNode) {
                    val memberPath = if (keyword == "allOf") path else "$path.$keyword"
                    findInvalidDefault(member, memberPath, pointer.append(keyword).append(index), compiledSchema)
                        ?.let { return it }
                }
            }
        }

        return null
    }

    /**
     * Recurses into `properties` and `items` (including draft-07 tuple-form
     * `items`), applying [check] to each nested object schema and
     * short-circuiting on its first non-null result. Shared by
     * [findNegativeItemsBound], [findInvalidItemsRange], and
     * [findInvalidDefault], which differ only in how they handle composition
     * keywords (allOf/oneOf/anyOf) — negative-bound and default checking treat
     * each member independently, range-checking threads inherited bounds
     * through them — so that part stays with each caller.
     */
    private fun <T> recurseIntoPropertiesAndItems(
        schema: ObjectNode,
        path: String,
        check: (ObjectNode, String) -> T?,
    ): T? = recurseIntoPropertiesAndItems(schema, path, NodePath(PathType.JSON_POINTER)) { node, nodePath, _ ->
        check(node, nodePath)
    }

    /**
     * As above, also handing [check] each nested schema's JSON Pointer from the
     * contract root, for a caller that must address it inside a compiled schema.
     */
    private fun <T> recurseIntoPropertiesAndItems(
        schema: ObjectNode,
        path: String,
        pointer: NodePath,
        check: (ObjectNode, String, NodePath) -> T?,
    ): T? {
        (schema.get("properties") as? ObjectNode)?.let { properties ->
            for ((name, prop) in properties.properties()) {
                if (prop is ObjectNode) {
                    check(prop, "$path.$name", pointer.append("properties").append(name))?.let { return it }
                }
            }
        }

        when (val items = schema.get("items")) {
            is ObjectNode -> check(items, "$path.items", pointer.append("items"))?.let { return it }

            is ArrayNode -> {
                for ((index, entry) in items.withIndex()) {
                    if (entry is ObjectNode) {
                        check(entry, "$path.items[$index]", pointer.append("items").append(index))?.let { return it }
                    }
                }
            }

            else -> Unit
        }

        return null
    }

    /**
     * Finds the first `pattern`, or `patternProperties` key, that does not compile as the validator
     * compiles it, and says where. Walks every keyword whose value is a schema, and only those: a
     * `pattern` key in a `default`, `enum` or `const` value is data, and a field may be called
     * `pattern`.
     */
    private fun findInvalidPattern(schema: JsonNode, path: String): String? {
        if (schema !is ObjectNode) return null
        fun invalid(regex: String): String? = try {
            BoundedRegularExpressionFactory.compile(regex)
            null
        } catch (e: PatternSyntaxException) {
            e.description
        }

        schema.get("pattern")?.takeIf { it.isString }?.let { pattern ->
            invalid(pattern.asString())?.let { return "Property \"$path\" has a \"pattern\" that is not a regular expression: $it" }
        }
        (schema.get("patternProperties") as? ObjectNode)?.propertyNames()?.forEach { key ->
            invalid(key)?.let { return "Property \"$path\" has a \"patternProperties\" key that is not a regular expression: $it" }
        }

        (schema.get("properties") as? ObjectNode)?.properties()?.forEach { (name, child) ->
            findInvalidPattern(child, "$path.$name")?.let { return it }
        }
        for (keyword in SCHEMA_MAP_KEYWORDS) {
            (schema.get(keyword) as? ObjectNode)?.properties()?.forEach { (name, child) ->
                findInvalidPattern(child, "$path.$keyword.$name")?.let { return it }
            }
        }
        for (keyword in SCHEMA_KEYWORDS) {
            when (val child = schema.get(keyword)) {
                is ObjectNode -> findInvalidPattern(child, "$path.$keyword")?.let { return it }

                is ArrayNode -> child.forEachIndexed { index, member ->
                    findInvalidPattern(member, "$path.$keyword[$index]")?.let { return it }
                }

                else -> Unit
            }
        }
        return null
    }

    /**
     * Finds the first schema location where `minItems` or `maxItems` is
     * negative. The JSON Schema meta-schema declares both keywords
     * non-negative, but networknt's compilation step does not itself enforce
     * that against the meta-schema, so a negative bound would otherwise pass
     * [validateSchema] silently. No inheritance needed here — the check is
     * local to each node's own keywords.
     */
    private fun findNegativeItemsBound(schema: ObjectNode, path: String): Pair<String, String>? {
        for (keyword in listOf("minItems", "maxItems")) {
            schema.get(keyword)?.takeIf { it.isNumber }?.asDouble()?.let {
                if (it < 0) return path to keyword
            }
        }

        recurseIntoPropertiesAndItems(schema, path, ::findNegativeItemsBound)?.let { return it }

        for (keyword in listOf("allOf", "oneOf", "anyOf")) {
            val members = schema.get(keyword) as? ArrayNode ?: continue
            for (member in members) {
                if (member is ObjectNode) {
                    val memberPath = if (keyword == "allOf") path else "$path.$keyword"
                    findNegativeItemsBound(member, memberPath)?.let { return it }
                }
            }
        }

        return null
    }

    /**
     * Finds the path of the first schema location whose *effective* `minItems`/
     * `maxItems` is unsatisfiable (`maxItems < minItems`) — otherwise-valid JSON
     * Schema (both keywords are independently non-negative integers per the
     * meta-schema, enforced separately by [findNegativeItemsBound]) that
     * describes an array no value can ever match. Recurses
     * into `properties`, `items` (including draft-07 tuple-form `items`), and
     * composition keywords so the check applies uniformly whether the schema
     * was assembled by the visual editor or submitted directly.
     *
     * `inheritedMinItems`/`inheritedMaxItems` carry bounds down from an
     * enclosing node's own keywords (and its `allOf` members, which apply
     * unconditionally alongside it) into a chosen `oneOf`/`anyOf` branch, since
     * those bounds hold regardless of which branch matches. `allOf` members are
     * narrowed together with the node's own keywords — `minItems` takes the
     * tightest (largest) lower bound, `maxItems` the tightest (smallest) upper
     * bound — mirroring the editor's own allOf-merge semantics.
     */
    private fun findInvalidItemsRange(
        schema: ObjectNode,
        path: String,
        inheritedMinItems: Double? = null,
        inheritedMaxItems: Double? = null,
    ): String? {
        val allOfMembers = (schema.get("allOf") as? ArrayNode)?.filterIsInstance<ObjectNode>() ?: emptyList()

        var effectiveMinItems = inheritedMinItems
        var effectiveMaxItems = inheritedMaxItems
        for (node in listOf(schema) + allOfMembers) {
            node.get("minItems")?.takeIf { it.isNumber }?.asDouble()?.let {
                effectiveMinItems = maxOf(effectiveMinItems ?: it, it)
            }
            node.get("maxItems")?.takeIf { it.isNumber }?.asDouble()?.let {
                effectiveMaxItems = minOf(effectiveMaxItems ?: it, it)
            }
        }

        val min = effectiveMinItems
        val max = effectiveMaxItems
        if (min != null && max != null && max < min) return path

        recurseIntoPropertiesAndItems(schema, path) { node, nodePath ->
            findInvalidItemsRange(node, nodePath)
        }?.let { return it }

        for (member in allOfMembers) {
            findInvalidItemsRange(member, path, effectiveMinItems, effectiveMaxItems)?.let { return it }
        }

        for (keyword in listOf("oneOf", "anyOf")) {
            val members = schema.get(keyword) as? ArrayNode ?: continue
            for (member in members) {
                if (member is ObjectNode) {
                    findInvalidItemsRange(member, "$path.$keyword", effectiveMinItems, effectiveMaxItems)
                        ?.let { return it }
                }
            }
        }

        return null
    }

    private fun requiresObjectAtRoot(
        schema: ObjectNode,
        root: ObjectNode,
        resolvingReferences: Set<String>,
    ): Boolean {
        val type = schema.get("type")
        if (type?.isString == true && type.asString() == "object") return true

        val reference = schema.get("\$ref")?.takeIf(JsonNode::isString)?.asString()
        if (reference != null && reference.startsWith("#/") && reference !in resolvingReferences) {
            val target = root.at(reference.removePrefix("#")) as? ObjectNode
            if (target != null && !target.isMissingNode) {
                if (requiresObjectAtRoot(target, root, resolvingReferences + reference)) return true
            }
        }

        val allOf = schema.get("allOf") as? ArrayNode
        if (allOf?.any { it is ObjectNode && requiresObjectAtRoot(it, root, resolvingReferences) } == true) {
            return true
        }

        return listOf("oneOf", "anyOf").any { keyword ->
            val members = schema.get(keyword) as? ArrayNode
            members != null &&
                members.size() > 0 &&
                members.all {
                    it is ObjectNode && requiresObjectAtRoot(it, root, resolvingReferences)
                }
        }
    }

    /**
     * Validates data against a JSON Schema, and each placeholder in its rich text against the fields
     * of the data contract ([RichTextPlaceholders]).
     *
     * @param schema The JSON Schema as an ObjectNode
     * @param data The data to validate as an ObjectNode
     * @return List of validation errors, empty if valid
     */
    fun validate(schema: BundledSchema, data: ObjectNode): List<ValidationError> {
        val schemaJson = objectMapper.writeValueAsString(relaxDateTimeForValidation(schema.node))
        val dataJson = objectMapper.writeValueAsString(data)

        val jsonSchema = registryFor(schema).getSchema(schemaJson)
        val errors = try {
            RegexBudget.run { jsonSchema.validate(dataJson, InputFormat.JSON) }
        } catch (e: RegexBudgetExceededException) {
            return listOf(ValidationError(e.message!!, "$"))
        }

        return errors.map { error -> ValidationError(error.message, error.instanceLocation.toString()) } +
            unknownPlaceholders(schema, data).map { ValidationError(it.message, it.location) }
    }

    private fun unknownPlaceholders(schema: BundledSchema, data: ObjectNode): List<RichTextPlaceholders.Unknown> {
        @Suppress("UNCHECKED_CAST")
        val fieldView = objectMapper.convertValue(schema.fieldView, Map::class.java) as Map<String, Any?>

        @Suppress("UNCHECKED_CAST")
        val dataMap = objectMapper.convertValue(data, Map::class.java) as Map<String, Any?>
        return RichTextPlaceholders.unknown(fieldView, dataMap)
    }

    /**
     * Validates data against a JSON Schema like [validate], keeping each violation's keyword,
     * JSON Pointer location and named property instead of flattening them into a message.
     */
    fun validateDetailed(schema: BundledSchema, data: ObjectNode): List<SchemaViolation> {
        val schemaJson = objectMapper.writeValueAsString(relaxDateTimeForValidation(schema.node))
        val jsonSchema = registryFor(schema).getSchema(schemaJson)
        val errors = try {
            RegexBudget.run { jsonSchema.validate(objectMapper.writeValueAsString(data), InputFormat.JSON) }
        } catch (e: RegexBudgetExceededException) {
            return listOf(SchemaViolation(keyword = "pattern", pointer = "", property = null, message = e.message!!, conditional = false))
        }

        return errors.map { error ->
            val evaluationPath = error.evaluationPath
            SchemaViolation(
                keyword = error.keyword ?: "",
                pointer = error.instanceLocation.toJsonPointer(),
                property = error.property,
                message = error.message,
                conditional = (0 until evaluationPath.nameCount).any { evaluationPath.getName(it) in CONDITIONAL_KEYWORDS },
            )
        } + unknownPlaceholders(schema, data).map { SchemaViolation(keyword = RichTextPlaceholders.KEYWORD, pointer = it.pointer, property = null, message = it.message, conditional = false) }
    }

    private fun NodePath.toJsonPointer(): String = (0 until nameCount).joinToString("") { index ->
        "/" + getElement(index).toString().replace("~", "~0").replace("/", "~1")
    }

    /**
     * Fills in each property's `default` where the caller's data has no value
     * for it, recursing into nested `object` properties. An existing value —
     * including an explicit `null` — is left untouched: a `default` only
     * stands in for an *absent* key, per JSON Schema's own definition of the
     * keyword. Composition keywords (`allOf`/`oneOf`/`anyOf`) are not expanded
     * here, matching the editor's scalar-only support for authoring a default.
     */
    fun applyDefaults(fields: FieldView, data: ObjectNode): ObjectNode = data.deepCopy().also { applyDefaultsInPlace(fields.node, it) }

    private fun applyDefaultsInPlace(schema: ObjectNode, data: ObjectNode) {
        val properties = schema.get("properties") as? ObjectNode ?: return
        for ((name, propSchema) in properties.properties()) {
            if (propSchema !is ObjectNode) continue

            if (!data.has(name)) {
                propSchema.get("default")?.let { default -> data.set(name, default.deepCopy()) }
            }

            (data.get(name) as? ObjectNode)?.let { nested -> applyDefaultsInPlace(propSchema, nested) }
        }
    }

    /**
     * RFC 3339 `date-time` mandates a UTC offset, but Epistola treats a datetime
     * **without** an offset as a local wall-clock value ("time is time") and only
     * converts to the render timezone when an offset *is* present. So an author
     * may set, or omit, a timezone on a date-time field, and both must validate.
     *
     * networknt asserts the `date-time` format here (its strict format check is
     * enabled for the configured 2020-12 dialect), which rejects the offset-less
     * form, so for validation we replace
     * `format: date-time` with a pattern accepting both an offset-bearing RFC 3339
     * instant and a naive local date-time. The relaxation applies only to the
     * copy handed to the validator — the stored contract schema keeps
     * `format: date-time` as its semantic annotation.
     */
    private fun relaxDateTimeForValidation(schema: ObjectNode): ObjectNode = schema.deepCopy().also(::relaxDateTimeInPlace)

    private fun relaxDateTimeInPlace(node: JsonNode) {
        when (node) {
            is ObjectNode -> {
                val format = node.get("format")
                if (format != null && format.isString && format.asString() == "date-time") {
                    node.remove("format")
                    if (!node.has("pattern")) node.put("pattern", LENIENT_DATE_TIME_PATTERN)
                }
                node.properties().forEach { (_, child) -> relaxDateTimeInPlace(child) }
            }

            is ArrayNode -> node.forEach(::relaxDateTimeInPlace)

            else -> Unit
        }
    }

    /**
     * Validates all data examples against a JSON Schema, after [applyDefaults] — an
     * example is preview data, so it passes wherever generation would accept it.
     *
     * @param schema The JSON Schema as an ObjectNode
     * @param examples The list of named data examples to validate
     * @return Map of example key to list of validation errors (only includes examples with errors); an
     *   example without a key is keyed as storing it would key it. A name need not be unique, a key is.
     */
    fun validateExamples(
        contract: ResolvedContract,
        examples: List<DataExample>,
    ): Map<String, List<ValidationError>> = assignDataExampleKeys(examples)
        .associate { example -> checkNotNull(example.key) to validate(contract.schema, applyDefaults(contract.fields, example.data)) }
        .filterValues { errors -> errors.isNotEmpty() }

    /**
     * Analyzes schema compatibility with existing data examples.
     * Returns migration suggestions for incompatible examples instead of just errors.
     *
     * @param schema The new JSON Schema to validate against
     * @param examples The list of existing data examples
     * @return SchemaCompatibilityResult with compatibility status and migration suggestions
     */
    fun analyzeCompatibility(
        contract: ResolvedContract,
        examples: List<DataExample>,
    ): SchemaCompatibilityResult {
        if (examples.isEmpty()) {
            return SchemaCompatibilityResult.compatible()
        }

        val migrations = mutableListOf<MigrationSuggestion>()
        val errors = mutableListOf<ValidationError>()

        for (example in examples) {
            val validationErrors = validate(contract.schema, applyDefaults(contract.fields, example.data))

            for (error in validationErrors) {
                val migration = analyzeMigration(example, error, contract.fields.node)
                if (migration != null) {
                    migrations.add(migration)
                } else {
                    errors.add(error)
                }
            }
        }

        return SchemaCompatibilityResult(
            compatible = migrations.isEmpty() && errors.isEmpty(),
            errors = errors,
            migrations = migrations,
        )
    }

    /**
     * Analyzes a validation error and determines if it can be auto-migrated.
     *
     * @param example The data example with the error
     * @param error The validation error to analyze
     * @param schema The target schema
     * @return MigrationSuggestion if migration is possible, null otherwise
     */
    private fun analyzeMigration(
        example: DataExample,
        error: ValidationError,
        schema: ObjectNode,
    ): MigrationSuggestion? {
        val issueType = detectIssueType(error)
        val currentValue = getValueAtPath(example.data, error.path)
        val expectedType = getExpectedType(schema, error.path)

        return when (issueType) {
            ValidationIssueType.TYPE_MISMATCH -> {
                val (suggestedValue, autoMigratable) = tryConvertValue(currentValue, expectedType)
                MigrationSuggestion(
                    exampleId = example.id,
                    exampleName = example.name,
                    path = error.path,
                    issue = issueType,
                    currentValue = currentValue,
                    expectedType = expectedType,
                    suggestedValue = suggestedValue,
                    autoMigratable = autoMigratable,
                )
            }

            ValidationIssueType.MISSING_REQUIRED -> {
                MigrationSuggestion(
                    exampleId = example.id,
                    exampleName = example.name,
                    path = error.path,
                    issue = issueType,
                    currentValue = null,
                    expectedType = expectedType,
                    suggestedValue = null,
                    autoMigratable = false,
                )
            }

            ValidationIssueType.UNKNOWN_FIELD -> {
                null // Unknown fields don't need migration suggestions
            }
        }
    }

    /**
     * Detects the type of validation issue from an error message.
     */
    private fun detectIssueType(error: ValidationError): ValidationIssueType {
        val message = error.message.lowercase()
        return when {
            message.contains("type") -> ValidationIssueType.TYPE_MISMATCH

            message.contains("required") -> ValidationIssueType.MISSING_REQUIRED

            message.contains("additional") || message.contains("unrecognized") ->
                ValidationIssueType.UNKNOWN_FIELD

            else -> ValidationIssueType.TYPE_MISMATCH // Default to type mismatch
        }
    }

    /**
     * Gets the value at a JSON path in the data.
     */
    private fun getValueAtPath(data: ObjectNode, path: String): JsonNode? {
        if (path.isEmpty() || path == "$") {
            return data
        }

        // Parse JSON Pointer path (e.g., "$.field" or "/field")
        val segments = path
            .removePrefix("$.")
            .removePrefix("$")
            .removePrefix("/")
            .split(".", "/")
            .filter { it.isNotEmpty() }

        var current: JsonNode = data
        for (segment in segments) {
            current = when {
                current.isObject -> current.get(segment) ?: return null

                current.isArray -> {
                    val index = segment.toIntOrNull() ?: return null
                    current.get(index) ?: return null
                }

                else -> return null
            }
        }
        return current
    }

    /**
     * Gets the expected type from the schema at a given path.
     */
    private fun getExpectedType(schema: ObjectNode, path: String): String {
        val segments = path
            .removePrefix("$.")
            .removePrefix("$")
            .removePrefix("/")
            .split(".", "/")
            .filter { it.isNotEmpty() }

        var current: JsonNode = schema
        for (segment in segments) {
            // Navigate through properties
            val properties = current.get("properties")
            if (properties != null && properties.has(segment)) {
                current = properties.get(segment)
            } else if (current.get("items") != null) {
                // Array item type
                current = current.get("items")
                val props = current.get("properties")
                if (props != null && props.has(segment)) {
                    current = props.get(segment)
                }
            }
        }

        return current.schemaType() ?: "unknown"
    }

    /**
     * Attempts to convert a value to the expected type.
     *
     * @return Pair of (suggested value, is auto-migratable)
     */
    private fun tryConvertValue(currentValue: JsonNode?, expectedType: String): Pair<JsonNode?, Boolean> {
        if (currentValue == null) {
            return Pair(null, false)
        }

        return when (expectedType) {
            "string" -> tryConvertToString(currentValue)
            "number", "integer" -> tryConvertToNumber(currentValue, expectedType)
            "boolean" -> tryConvertToBoolean(currentValue)
            else -> Pair(null, false)
        }
    }

    private fun tryConvertToString(value: JsonNode): Pair<JsonNode?, Boolean> = when {
        value.isString -> Pair(value, true)

        value.isNumber || value.isBoolean -> {
            val stringValue = objectMapper.valueToTree<JsonNode>(value.asString())
            Pair(stringValue, true)
        }

        else -> Pair(null, false) // Objects/arrays cannot be auto-converted to string
    }

    private fun tryConvertToNumber(value: JsonNode, expectedType: String): Pair<JsonNode?, Boolean> = when {
        value.isNumber -> Pair(value, true)

        value.isString -> {
            val text = value.asString()
            val number = if (expectedType == "integer") {
                text.toLongOrNull()?.let { objectMapper.valueToTree<JsonNode>(it) }
            } else {
                text.toDoubleOrNull()?.let { objectMapper.valueToTree<JsonNode>(it) }
            }
            if (number != null) Pair(number, true) else Pair(null, false)
        }

        else -> Pair(null, false)
    }

    private fun tryConvertToBoolean(value: JsonNode): Pair<JsonNode?, Boolean> = when {
        value.isBoolean -> Pair(value, true)

        value.isString -> {
            val text = value.asString().lowercase()
            when (text) {
                "true", "1", "yes" -> Pair(objectMapper.valueToTree(true), true)
                "false", "0", "no" -> Pair(objectMapper.valueToTree(false), true)
                else -> Pair(null, false)
            }
        }

        value.isNumber -> {
            val boolValue = value.asInt() != 0
            Pair(objectMapper.valueToTree(boolValue), true)
        }

        else -> Pair(null, false)
    }

    companion object {
        /** Keywords whose subschemas apply to one branch only, not unconditionally. */
        private val CONDITIONAL_KEYWORDS = setOf("anyOf", "oneOf", "not", "if", "then", "else")

        /** Valid field name: starts with letter or underscore, contains only letters, digits, underscores. */
        private val VALID_FIELD_NAME_RE = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")

        /**
         * Accepts an RFC 3339 instant (`…Z` / `±HH:MM`) **or** a naive local
         * date-time (no offset). Seconds are optional; fractional seconds are
         * only allowed when seconds are present (a bare `…:mm.fff` is invalid).
         *
         * Uppercase `T` / `Z` only: the generation-side renderer parses these
         * values with `OffsetDateTime.parse` / `LocalDateTime.parse`, which are
         * case-sensitive ISO. Accepting lowercase here would green-light values
         * the renderer later rejects. This still can't range-check fields, so
         * `2026-13-40T25:99` passes the shape check — calendar validity is left
         * to the parser at render time.
         */
        private const val LENIENT_DATE_TIME_PATTERN =
            "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2}(\\.\\d+)?)?(Z|[+-]\\d{2}:\\d{2})?$"
    }

    /**
     * Validates that all property names in a JSON Schema are valid identifiers.
     * Returns a list of invalid property name paths, empty if all are valid.
     */
    fun validatePropertyNames(schema: ObjectNode): List<String> {
        val invalid = mutableListOf<String>()
        collectInvalidPropertyNames(schema, "$", invalid)
        return invalid
    }

    private fun collectInvalidPropertyNames(
        schema: ObjectNode,
        basePath: String,
        invalid: MutableList<String>,
    ) {
        val properties = schema.get("properties") as? ObjectNode ?: return

        for ((name, propNode) in properties.properties()) {
            val path = basePath + "." + name

            if (!VALID_FIELD_NAME_RE.matches(name)) {
                invalid.add(path)
            }

            val type = propNode.schemaType()

            if (type == "object" && propNode is ObjectNode) {
                collectInvalidPropertyNames(propNode, path, invalid)
            } else if (type == "array") {
                val items = propNode.get("items") as? ObjectNode
                if (items != null && items.schemaType() == "object") {
                    collectInvalidPropertyNames(items, path + "[]", invalid)
                }
            }
        }
    }
}

/** Keywords whose value maps names to schemas (besides `properties`), across draft-07 and 2020-12. */
private val SCHEMA_MAP_KEYWORDS = listOf("patternProperties", "${'$'}defs", "definitions", "dependentSchemas", "dependencies")

/** Keywords whose value is a schema, or an array of them. */
private val SCHEMA_KEYWORDS = listOf(
    "items", "prefixItems", "additionalItems", "contains", "additionalProperties", "propertyNames",
    "unevaluatedItems", "unevaluatedProperties", "allOf", "anyOf", "oneOf", "not", "if", "then", "else",
)

/**
 * Result of validating a JSON Schema definition.
 */
sealed class SchemaValidationResult {
    data object Valid : SchemaValidationResult()
    data class Invalid(val message: String) : SchemaValidationResult()
}

fun JsonSchemaValidator.requireValidDataContractSchema(
    schema: ObjectNode,
    field: String = "dataModel",
) {
    val result = validateDataContractSchema(schema)
    if (result is SchemaValidationResult.Invalid) {
        throw ValidationException(field, result.message, ValidationCode.DATA_CONTRACT_SCHEMA_INVALID)
    }
}
