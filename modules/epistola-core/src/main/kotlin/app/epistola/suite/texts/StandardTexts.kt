// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextFields
import app.epistola.catalog.protocol.TextResource
import app.epistola.catalog.schema.DataContracts
import app.epistola.catalog.schema.DataTypeIdentity
import app.epistola.catalog.schema.DataTypeLookup
import app.epistola.catalog.schema.DataTypeScope
import app.epistola.catalog.schema.SchemaReference
import app.epistola.generation.FillOutput
import app.epistola.generation.FilledText
import app.epistola.generation.MissingPlaceholder
import app.epistola.generation.MissingReason
import app.epistola.generation.PlaceholderField
import app.epistola.generation.PlaceholderFields
import app.epistola.generation.RenderCulture
import app.epistola.generation.StandardTextFilling
import app.epistola.suite.catalog.dependencies.VisibleVersions
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.catalog.releases.versionIn
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.datatypes.DataTypeScopes
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.queries.ResolveFeatureToggles
import app.epistola.suite.generation.release.GenerationTarget
import app.epistola.suite.i18n.TenantLocaleResolver
import app.epistola.suite.mediator.query
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.SystemUser
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.contracts.queries.ResolveDataContract
import app.epistola.suite.templates.queries.variants.GetVariant
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.util.UUID

/** One text a field offers, filled in for a screen (ADR 0059, rules 2 to 4). */
data class TextOption(
    val key: String,
    /** The alias of the catalog it is in; null for the template's own. */
    val catalog: String?,
    /** The field of its data type it was filled in from; `""` for a contract based on that type, null for a text without one. */
    val about: String?,
    val name: String,
    val description: String?,
    val tags: List<String>,
    /** Its wording in the letter's language, filled in, each placeholder a mark ([FillOutput.MARKED]). */
    val content: List<Any?>,
    /** What the data leaves unfilled, in the order of the text. */
    val missing: List<MissingPlaceholder>,
    /** The `standardText` block that names it, to put in the field's value. */
    val block: Map<String, Any?>,
)

/** What a field offers: the [language] it was read in, and of the [total] texts it offers, at most the limit asked for. */
data class OfferedTexts(val language: String, val total: Int, val texts: List<TextOption>)

/** One standard text a letter uses (ADR 0059, rule 5): in which field and block, which text, and whether it was edited. */
data class TextUse(val field: String, val block: Int, val catalog: String?, val text: String, val about: String?, val edited: Boolean)

/** Why a letter's standard text cannot be filled in: [field] and [block] say where, [missing] what, when it is a placeholder. */
data class TextProblem(val field: String, val block: Int, val text: String?, val message: String, val code: ValidationCode, val missing: MissingPlaceholder? = null)

/**
 * A letter's data with each `standardText` block replaced by its text, filled in ([data]), what it
 * used ([uses]), and what could not be filled ([problems]). The data is unchanged when it names no text.
 */
data class FilledLetter(val data: ObjectNode, val uses: List<TextUse>, val problems: List<TextProblem>) {
    /** Refuses the letter with its first problem, naming the field, the text and the placeholder. */
    fun requireComplete(): FilledLetter {
        val problem = problems.firstOrNull() ?: return this
        throw ValidationException(problem.field, problem.message, problem.code)
    }
}

/**
 * Standard texts for one template at a catalog version already chosen (ADR 0059): what a rich-text
 * field offers ([offered]), and a letter's data with its texts filled in ([fill]). Both read the
 * template's data contract, the variant's language and culture, and the texts of the template's
 * catalog and of the catalogs a field takes texts from, at the versions that catalog version
 * declares.
 *
 * Read as the tenant's system user: who asks may generate documents, which is checked by the
 * message that calls this, and need not be allowed to view templates or references.
 */
@Component
class StandardTexts(
    private val jdbi: Jdbi,
    private val scopes: DataTypeScopes,
    private val texts: TextStore,
    private val localeResolver: TenantLocaleResolver,
) {
    private val mapper = JsonMapper.builder().build()

    /** Whether the standard-texts feature, alpha, is on for [tenantKey]. */
    fun available(tenantKey: TenantKey): Boolean = ResolveFeatureToggles(tenantKey).query()[KnownFeatures.STANDARD_TEXTS] == true

    /** Refuses while standard texts are off for [tenantKey]. */
    fun requireAvailable(tenantKey: TenantKey) {
        if (!available(tenantKey)) {
            throw ValidationException("field", "Standard texts are off for this tenant", ValidationCode.STANDARD_TEXTS_UNAVAILABLE)
        }
    }

    /**
     * What [field] (its place in the data, list positions given) of [templateId] offers in
     * [variantKey] at [at]: the texts of its offer that carry every one of [tags] and hold [words] in
     * their name or description, by name, at most [limit], each filled in from [data].
     */
    fun offered(
        templateId: TemplateId,
        variantKey: VariantKey,
        at: CatalogReleaseRef,
        field: String,
        data: Map<String, Any?>?,
        tags: List<String> = emptyList(),
        words: String? = null,
        limit: Int = Int.MAX_VALUE,
    ): OfferedTexts = asSystem(templateId.tenantKey) {
        val site = site(templateId, variantKey, at)
        val schemaPath = inSchema(field)
        val offer = site.view?.let { TextFields.at(it, schemaPath) }?.takeIf { it.isRichText }?.offer
            ?: throw ValidationException("field", "'$field' offers no standard texts in this template's data contract", ValidationCode.TEXT_FIELD_INVALID)

        jdbi.withHandle<OfferedTexts, Exception> { handle ->
            val reading = Reading(handle, site)
            val reached = reading.reach(offer)
            val catalogs = reached.catalogs
            val candidates = texts.offered(handle, templateId.tenantKey, catalogs.mapValues { it.value.catalog }, reached.selections, tags, words)
            val options = candidates.flatMap { text ->
                val alias = catalogs.entries.firstOrNull { it.value.catalog == text.id.catalogId }?.value?.alias
                val wording = alternative(text.resource, site.language) ?: return@flatMap emptyList()
                val fits = reading.fieldsFor(text.resource, alias, schemaPath) ?: return@flatMap emptyList()
                fits.places.map { about ->
                    val filled = reading.fill(wording, fits, about, field, data, FillOutput.MARKED, null)
                    TextOption(
                        key = text.key.value,
                        catalog = alias,
                        about = about,
                        name = text.name,
                        description = text.description,
                        tags = text.resource.tags,
                        content = filled.blocks,
                        missing = filled.missing,
                        block = block(text.key.value, alias, about.takeIf { fits.places.size > 1 }),
                    )
                }
            }
            OfferedTexts(site.language, options.size, options.take(limit))
        }
    }

    /**
     * [data], a letter's data for [templateId] in [variantKey] at [at], with each `standardText`
     * block in its rich-text fields replaced by its text, filled in for [output]: [FillOutput.PRINTED]
     * for a document, where what is missing becomes `[label]` and is listed as a problem. Data that
     * names no text is returned as it is, without reading anything.
     */
    fun fill(templateId: TemplateId, variantKey: VariantKey, at: CatalogReleaseRef, data: ObjectNode): FilledLetter {
        if (!namesAText(data)) return FilledLetter(data, emptyList(), emptyList())
        return asSystem(templateId.tenantKey) {
            val site = site(templateId, variantKey, at)

            @Suppress("UNCHECKED_CAST")
            val values = mapper.convertValue(data, Map::class.java) as Map<String, Any?>
            val fields = site.fields().flatMap { field -> TextFields.valuesAt(values, field.dataPath).map { (path, value) -> Triple(field, path, value) } }
                .filter { (_, _, value) -> namesInRichText(mapper.valueToTree(value)) }
            if (fields.isEmpty()) return@asSystem FilledLetter(data, emptyList(), emptyList())
            if (!available(templateId.tenantKey)) return@asSystem FilledLetter(data, emptyList(), listOf(TextProblem(fields.first().second, 0, null, "This letter names a standard text, but standard texts are off for this tenant", ValidationCode.STANDARD_TEXTS_UNAVAILABLE)))
            val uses = mutableListOf<TextUse>()
            val problems = mutableListOf<TextProblem>()
            val replaced = jdbi.withHandle<Map<String, Any?>, Exception> { handle ->
                val reading = Reading(handle, site)
                var result: Any? = values
                fields.forEach { (field, dataPath, value) ->
                    val doc = value as? Map<*, *> ?: return@forEach
                    val filled = reading.fillField(field, dataPath, doc, values, uses, problems)
                    if (namesInRichText(mapper.valueToTree(filled)) && problems.none { it.field == dataPath }) {
                        problems += TextProblem(dataPath, 0, null, "A standard text or mark is not allowed at this place in '$dataPath'", ValidationCode.STANDARD_TEXT_INVALID)
                    }
                    result = replaceAt(result, steps(dataPath), filled)
                }
                @Suppress("UNCHECKED_CAST")
                result as Map<String, Any?>
            }
            val filled: ObjectNode = mapper.valueToTree(replaced)
            FilledLetter(filled, uses, problems)
        }
    }

    /** What is read once per template, variant and version. */
    private class Site(
        val templateId: TemplateId,
        val at: CatalogReleaseRef,
        /** The contract's field view (contract ADR 0009 part 3b); null without a contract. */
        val view: Map<String, Any?>?,
        /** The contract as written, for the data types its fields are of. */
        val stored: Map<String, Any?>?,
        val language: String,
        val culture: RenderCulture,
    ) {
        /** Its rich-text fields. */
        fun fields(): List<TextFields.Field> = view?.let { TextFields.inSchema(it) }.orEmpty().filter { it.isRichText }
    }

    /** One catalog a field takes texts from: [alias] null for the template's own. */
    private data class Source(val catalog: CatalogId, val alias: String?)

    /** The catalog versions an offer reaches, by version id, the template's own first; and what each of its sources selects in them. */
    private class Reach(val catalogs: Map<UUID, Source>, val selections: List<TextSelection>)

    /** A text's data type and where the contract has it: [places] are the paths of its fields, or one null for a text without a data type. */
    private class Fits(val places: List<String?>, val fields: PlaceholderFields)

    /** Reads on one open [handle]. */
    private inner class Reading(private val handle: Handle, private val site: Site) {
        private val own: ContentVersion = handle.versionIn(site.at.catalog, site.at)
        private val ownScope: DataTypeScope = scopes.of(handle, own)
        private val declared = VisibleVersions.declaredBy(handle, own).filter { it.alias != null }.associateBy { it.alias!! }
        private val typeFields by lazy { site.stored?.let { DataContracts.dataTypeFields(it, ownScope) }.orEmpty() }
        private val versionsByAlias = mutableMapOf<String?, ContentVersion?>()

        /**
         * What [offer] reaches (ADR 0059, rule 2): each source's catalog versions, the template's own
         * for a source without a catalog, the one its alias declares, or for `*` the own and every
         * declared one; and what the source selects there. The own catalog is reached only when a
         * source names it; an alias the catalog does not declare reaches nothing.
         */
        fun reach(offer: TextFields.Offer): Reach {
            val ownSource = own.versionId?.let { it to Source(own.catalog, null) }
            val declaredSources = declared.map { (alias, version) -> version.versionId to Source(version.catalog, alias) }
            val selections = offer.sources.mapNotNull { source ->
                val versions = when (source.catalog) {
                    null -> listOfNotNull(ownSource)
                    ANY_TEXT_CATALOG -> listOfNotNull(ownSource) + declaredSources
                    else -> declaredSources.filter { it.second.alias == source.catalog }
                }
                versions.takeIf { it.isNotEmpty() }?.let { found -> found to TextSelection(found.map { it.first }, source.texts, source.tags) }
            }
            val catalogs = (listOfNotNull(ownSource) + declaredSources).filter { (id, _) -> selections.any { id in it.second.versions } }.toMap()
            return Reach(catalogs, selections.map { it.second })
        }

        private fun versionOf(alias: String?): ContentVersion? = versionsByAlias.getOrPut(alias) {
            if (alias == null) own else declared[alias]?.let { ContentVersion(it.catalog, it.versionId) }
        }

        /**
         * Where [text], of the catalog [alias] names, fits a field at [schemaPath]: once, for a text
         * without a data type; else at each field of the contract of the same data type the field
         * can reach. Null when it fits nowhere, or its data type cannot be found.
         */
        fun fieldsFor(text: TextResource, alias: String?, schemaPath: String): Fits? {
            val reference = text.dataType?.reference ?: return Fits(listOf(null), PlaceholderFields.NONE)
            val version = versionOf(alias) ?: return null
            val type = reference as? SchemaReference.DataType ?: return null
            val scope = if (alias == null) ownScope else scopes.of(handle, version)
            val found = scope.find(type.alias, type.key) as? DataTypeLookup.Found ?: return null
            val places = placesOf(found.dataType.identity, schemaPath)
            if (places.isEmpty()) return null

            @Suppress("UNCHECKED_CAST")
            val view = DataContracts.fieldView(mapOf("\$ref" to text.dataType!!.ref), scope)
            val fields = TextFields.simpleFields(view, throughLists = false).associate { it.path to PlaceholderField(it.type, it.format, it.required, it.label) }
            return Fits(places, PlaceholderFields(fields))
        }

        private fun placesOf(identity: DataTypeIdentity, schemaPath: String): List<String> = typeFields
            .filter { it.dataType == identity && it.path != schemaPath && TextFields.reaches(schemaPath, it.path) }
            .map { it.path }
            .distinct()

        /** [wording] filled from the object at [about] in [data], as it is for the field at [dataPath]; or [edited], a person's version of it. */
        fun fill(wording: TextAlternative, fits: Fits, about: String?, dataPath: String, data: Map<String, Any?>?, output: FillOutput, edited: List<Any?>?): FilledText {
            @Suppress("UNCHECKED_CAST")
            val source = about?.let { objectAt(data, it, dataPath) as? Map<String, Any?> }
            return if (edited == null) {
                StandardTextFilling.fill(wording.content, source, fits.fields, site.culture, output)
            } else {
                StandardTextFilling.fillEdited(edited, wording.content, source, fits.fields, site.culture, output)
            }
        }

        /** [doc], the value of [field] at [dataPath], with each standard text in it filled in for a document. */
        fun fillField(field: TextFields.Field, dataPath: String, doc: Map<*, *>, data: Map<String, Any?>, uses: MutableList<TextUse>, problems: MutableList<TextProblem>): Map<String, Any?> {
            TextFields.dataProblems(doc).forEach { problems += TextProblem(dataPath, 0, null, "'$dataPath': $it", ValidationCode.STANDARD_TEXT_INVALID) }
            val blocks = (doc["content"] as? List<*>).orEmpty()
            val byIndex = TextFields.standardTextsIn(doc).associateBy { it.index }
            val content = blocks.flatMapIndexed { index, block ->
                val named = byIndex[index] ?: return@flatMapIndexed listOf(block)
                val filled = fillBlock(field, dataPath, named, data, problems)
                if (filled != null) uses += TextUse(dataPath, index, named.catalog, named.text.orEmpty(), filled.second, named.edited)
                filled?.first?.blocks ?: emptyList()
            }
            @Suppress("UNCHECKED_CAST")
            return LinkedHashMap(doc as Map<String, Any?>).apply { put("content", content) }
        }

        private fun fillBlock(field: TextFields.Field, dataPath: String, block: TextFields.StandardText, data: Map<String, Any?>, problems: MutableList<TextProblem>): Pair<FilledText, String?>? {
            fun refuse(message: String): Pair<FilledText, String?>? {
                problems += TextProblem(dataPath, block.index, block.text, "'$dataPath': $message", ValidationCode.STANDARD_TEXT_INVALID)
                return null
            }
            val offer = field.offer ?: return refuse("this field offers no standard texts")
            val key = block.text ?: return refuse("a standard text block names no text")
            val named = block.catalog?.let { "'$key' of catalog '$it'" } ?: "'$key'"
            if (!offer.includes(block.catalog)) return refuse(block.catalog?.let { "the field takes no texts from catalog '$it'" } ?: "the field takes no texts from the template's own catalog")
            val version = versionOf(block.catalog) ?: return refuse("catalog '${block.catalog}' is not declared")
            val text = texts.byKeys(handle, version, listOf(key))[key] ?: return refuse("there is no standard text $named")
            if (!offer.takes(block.catalog, key, text.resource.tags)) return refuse("the field does not offer the standard text $named")
            val wording = alternative(text.resource, site.language) ?: return refuse("the standard text $named has no wording in '${site.language}'")
            val schemaPath = inSchema(dataPath)
            val fits = fieldsFor(text.resource, block.catalog, schemaPath) ?: return refuse("the data contract has no field of the data type of the standard text $named")
            val about = when {
                block.about != null && block.about in fits.places -> block.about
                block.about != null -> return refuse("'${block.about}' is not a field of the data type of the standard text $named")
                fits.places.size == 1 -> fits.places.single()
                else -> return refuse("the standard text $named fits ${fits.places.joinToString { "'$it'" }}; the block says which with 'about'")
            }
            val filled = fill(wording, fits, about, dataPath, data, FillOutput.PRINTED, block.content)
            filled.missing.forEach { missing ->
                val message = when (missing.reason) {
                    MissingReason.VALUE -> "the standard text $named needs a value for '${missing.label}'"
                    MissingReason.BLANK -> "the standard text $named still has the blank '${missing.label}'"
                    MissingReason.UNKNOWN -> "the standard text $named has no placeholder '${missing.id}'"
                }
                problems += TextProblem(dataPath, block.index, key, "'$dataPath': $message", ValidationCode.STANDARD_TEXT_INCOMPLETE, missing)
            }
            return filled to about
        }
    }

    private fun site(templateId: TemplateId, variantKey: VariantKey, at: CatalogReleaseRef): Site {
        val contract = ResolveDataContract(templateId, catalogVersion = at).query()?.contract

        @Suppress("UNCHECKED_CAST")
        val view = contract?.let { mapper.convertValue(it.fields.node, Map::class.java) as Map<String, Any?> }

        @Suppress("UNCHECKED_CAST")
        val stored = GetDataContract(templateId, catalogVersion = at).query()?.dataModel?.let { mapper.convertValue(it, Map::class.java) as Map<String, Any?> }
        val attributes = GetVariant(VariantId(variantKey, templateId), catalogVersion = at).query()?.attributes.orEmpty()
        val tenant = checkNotNull(GetTenant(templateId.tenantKey).query()) { "Tenant ${templateId.tenantKey} not found" }
        return Site(templateId, at, view, stored, localeResolver.resolve(tenant, attributes), localeResolver.resolveCulture(tenant, attributes))
    }

    private fun <T> asSystem(tenantKey: TenantKey, block: () -> T): T = SecurityContext.runWithPrincipal(SystemUser.principalForTenant(tenantKey)) { block() }

    companion object {
        private val LIST_POSITION = Regex("""\[\d+]""")

        /** [dataPath] (`decisions[1].note`) as the contract names the field (`decisions[].note`). */
        fun inSchema(dataPath: String): String = dataPath.replace(LIST_POSITION, "[]")

        /**
         * The alternative of [text] that fits a letter in [language] (rule 3): the one in that
         * language, or in a language it starts with (`nl` fits `nl-NL`), case aside; of two, the
         * longer tag. Null when none fits: the text is then not offered.
         */
        fun alternative(text: TextResource, language: String): TextAlternative? {
            val wanted = language.lowercase()
            return text.alternatives
                .filter { wanted == it.language.lowercase() || wanted.startsWith(it.language.lowercase() + "-") }
                .maxByOrNull { it.language.length }
        }

        /** What [target], a generation target of [catalog], renders: its release, or the draft it follows. */
        fun at(catalog: CatalogId, target: GenerationTarget): CatalogReleaseRef = target.draft?.let { CatalogReleaseRef(catalog, DraftRef.Id(it.draftId)) }
            ?: CatalogReleaseRef(catalog, DraftRef.Released(checkNotNull(target.releaseVersion) { "A target is a release or a draft" }))

        /** What [request] is bound to: its release, or its draft. */
        fun at(request: DocumentGenerationRequest): CatalogReleaseRef = request.releaseVersion?.let { CatalogReleaseRef(request.catalogId, DraftRef.Released(it)) }
            ?: request.draftId?.let { CatalogReleaseRef(request.catalogId, DraftRef.Id(it)) }
            ?: error("A request bound to neither a release nor a draft predates 2.0")

        /** The `standardText` block naming text [key], with [catalog] and [about] when given. */
        fun block(key: String, catalog: String?, about: String?): Map<String, Any?> = mapOf(
            "type" to TextFields.STANDARD_TEXT,
            "attrs" to buildMap {
                put("text", key)
                catalog?.let { put("catalog", it) }
                about?.let { put("about", it) }
            },
        )

        /** A cheap prefilter only. Business data must never be interpreted from this result alone. */
        fun namesAText(data: tools.jackson.databind.JsonNode?): Boolean {
            if (data == null) return false
            if (data.isObject) {
                val type = data.get("type")?.takeIf { it.isString }?.asString()
                if (type == TextFields.STANDARD_TEXT || type == TextFields.FIELD) return true
            }
            return (data.isObject || data.isArray) && data.any { namesAText(it) }
        }

        /** Inspect ProseMirror nodes through content only, never arbitrary business objects or attrs. */
        private fun namesInRichText(node: tools.jackson.databind.JsonNode?): Boolean {
            if (node == null) return false
            if (node.isArray) return node.any(::namesInRichText)
            if (!node.isObject) return false
            val type = node.get("type")?.takeIf { it.isString }?.asString()
            return type == TextFields.FIELD || type == TextFields.STANDARD_TEXT || namesInRichText(node.get("content"))
        }

        /**
         * The steps of [path], a place in the data (`decisions[1].note` is `decisions`, `1`, `note`):
         * a name, or a list position as a number.
         */
        fun steps(path: String): List<Any> = buildList {
            if (path.isEmpty()) return@buildList
            path.split('.').forEach { part ->
                val name = part.substringBefore('[')
                if (name.isNotEmpty()) add(name)
                Regex("""\[(\d+)]""").findAll(part).forEach { add(it.groupValues[1].toInt()) }
            }
        }

        /**
         * The value at [about], a field of the contract (`decisions[].case`, `""` for the root), as
         * seen from the field at [dataPath] (`decisions[1].note`): each list it passes is the list
         * item the field is in.
         */
        fun objectAt(data: Map<String, Any?>?, about: String, dataPath: String): Any? {
            if (about.isEmpty()) return data
            val field = steps(dataPath)
            val schemaSteps = TextFields.parse(about)
            var current: Any? = data
            schemaSteps.forEachIndexed { index, step ->
                current = if (step == "[]") {
                    val position = field.getOrNull(index) as? Int ?: return null
                    (current as? List<*>)?.getOrNull(position)
                } else {
                    (current as? Map<*, *>)?.get(step)
                }
                if (current == null) return null
            }
            return current
        }

        /** [root] with the value at [steps] replaced by [value]; the containers on the way are copied. */
        fun replaceAt(root: Any?, steps: List<Any>, value: Any?): Any? {
            if (steps.isEmpty()) return value
            return when (val step = steps.first()) {
                is Int -> (root as? List<*>)?.toMutableList()?.also { it[step] = replaceAt(it[step], steps.drop(1), value) } ?: root
                else -> (root as? Map<*, *>)?.let { LinkedHashMap(it).apply { put(step, replaceAt(it[step], steps.drop(1), value)) } } ?: root
            }
        }
    }
}
