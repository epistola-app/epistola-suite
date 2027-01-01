// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextFields
import app.epistola.catalog.protocol.TextPlaceholder
import app.epistola.catalog.protocol.TextResource
import app.epistola.generation.PlaceholderValue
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
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.queries.ResolveFeatureToggles
import app.epistola.suite.generation.release.GenerationTarget
import app.epistola.suite.i18n.TenantLocaleResolver
import app.epistola.suite.mediator.query
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.SystemUser
import app.epistola.suite.templates.contracts.queries.ResolveDataContract
import app.epistola.suite.templates.queries.variants.GetVariant
import app.epistola.suite.templates.validation.FieldView
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.util.UUID

/** What a placeholder of an offered text is, once the template and the data sent have been read (ADR 0059, rule 3). */
enum class PlaceholderStatus(val wire: String) {
    /** A `value` node, and the data sent gives a value. */
    FOUND("found"),

    /** A `value` node, but the data sent gives none where one must be. */
    MISSING("missing"),

    /** A `blank` node: the template cannot give it, its role being unbound or the bound object without that field. */
    UNMAPPED("unmapped"),

    /** A `blank` node: the text leaves it to the person. */
    BLANK("blank"),
}

/** One placeholder of an offered text: its [id], [label] and [status], and with [PlaceholderStatus.FOUND] the [value] for display. */
data class OfferedPlaceholder(val id: String, val label: String, val status: PlaceholderStatus, val value: String? = null)

/** How many of a text's placeholders the data sent gives ([found]), the template can give but the data does not ([missing]), and the person writes ([blanks]). */
data class TextSummary(val found: Int, val missing: Int, val blanks: Int)

/** One text a field offers, ready for the field (ADR 0059, rules 3 and 4). */
data class TextOption(
    val key: String,
    /** The alias of the catalog it is in; null for the template's own. */
    val catalog: String?,
    val name: String,
    val description: String?,
    val tags: List<String>,
    /** Its wording for the letter, as `richtext-block-v2` blocks: values as `value` nodes, what cannot be filled as `blank` nodes. */
    val content: List<Any?>,
    /** Every placeholder, in the order of the wording. */
    val placeholders: List<OfferedPlaceholder>,
    val summary: TextSummary,
)

/** What a field offers: the [language] it was read in, and of the [total] texts it offers, at most the limit asked for. */
data class OfferedTexts(val language: String, val total: Int, val texts: List<TextOption>)

/** One standard text a letter says it used (`attrs.texts`), in which [field]: for counting only. */
data class TextUse(val field: String, val catalog: String?, val text: String)

/** Why a letter's rich text cannot be generated: [field] says where, [text] which text, when a value names one. */
data class TextProblem(val field: String, val text: String?, val message: String, val code: ValidationCode)

/**
 * A letter's data with each `value` node of its rich-text fields filled in ([data]), the texts it says
 * it used ([uses]), and what keeps it from being generated ([problems]). The data is unchanged when
 * it holds no value or blank.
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
 * field offers ([offered]), and a letter's data with its texts' values filled in ([fill]). Both read
 * the template's data contract, the variant's language, attributes and culture, and the texts of the
 * template's catalog and of the catalogs it declares, at the versions that catalog version pins.
 *
 * Every expression that runs is a released one: a role's binding on the field's offer, or a
 * placeholder's expression in a text. A letter's data holds only `value` nodes that name them.
 *
 * Read as the tenant's system user: who asks may generate documents, which is checked by the
 * message that calls this, and need not be allowed to view templates or references.
 */
@Component
class StandardTexts(
    private val jdbi: Jdbi,
    private val texts: TextStore,
    private val localeResolver: TenantLocaleResolver,
    private val schemaValidator: JsonSchemaValidator,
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
     * their name or description, by name, at most [limit]. Each comes with what the template and
     * [data] make of its placeholders (rule 3). Every text is read to count what the field offers,
     * but only those answered are worked out: that runs each placeholder's expression over [data],
     * which a form sends in on every change.
     */
    fun offered(
        templateId: TemplateId,
        variantKey: VariantKey,
        at: CatalogReleaseRef,
        field: String,
        data: Map<String, Any?>?,
        tags: List<String> = emptyList(),
        words: String? = null,
        limit: Int,
    ): OfferedTexts = asSystem(templateId.tenantKey) {
        val site = site(templateId, variantKey, at)
        val schemaPath = inSchema(field)
        val textField = site.view?.let { TextFields.at(it, schemaPath) }?.takeIf { it.isRichText && it.offer != null }
            ?: throw ValidationException("field", "'$field' offers no standard texts in this template's data contract", ValidationCode.TEXT_FIELD_INVALID)
        val offer = checkNotNull(textField.offer)

        jdbi.withHandle<OfferedTexts, Exception> { handle ->
            val reading = Reading(handle, site)
            val reached = reading.reach(offer)
            val catalogs = reached.catalogs
            val candidates = texts.offered(handle, templateId.tenantKey, catalogs.mapValues { it.value.catalog }, reached.selections, tags, words)
            val fitting = candidates.mapNotNull { text ->
                val alias = catalogs.entries.firstOrNull { it.value.catalog == text.id.catalogId }?.value?.alias
                site.wordingOf(text.resource)?.let { Triple(text, alias, it) }
            }
            val mapping = Mapping(site.view, schemaPath, offer.roles)
            val given = site.withDefaults(data.orEmpty())
            val options = fitting.take(limit).map { (text, alias, wording) ->
                val placeholders = text.resource.placeholders.associateBy { it.id }
                val statuses = TextFields.placeholdersIn(wording.content).filterNotNull().distinct().map { id ->
                    statusOf(placeholders[id], id, mapping, field, given, site.culture)
                }
                val byId = statuses.associateBy { it.id }
                TextOption(
                    key = text.key.value,
                    catalog = alias,
                    name = text.name,
                    description = text.description,
                    tags = text.resource.tags,
                    content = forField(wording.content, text.key.value, alias, byId),
                    placeholders = statuses,
                    summary = TextSummary(
                        found = statuses.count { it.status == PlaceholderStatus.FOUND },
                        missing = statuses.count { it.status == PlaceholderStatus.MISSING },
                        blanks = statuses.count { it.status == PlaceholderStatus.UNMAPPED || it.status == PlaceholderStatus.BLANK },
                    ),
                )
            }
            OfferedTexts(site.language, fitting.size, options)
        }
    }

    /**
     * [data], a letter's data for [templateId] in [variantKey] at [at], with each `value` node in its
     * rich-text fields replaced by what it prints (rule 4). A `blank` left in, a value that must be
     * there and is not, and a value the release cannot fill in are [FilledLetter.problems], and
     * print as `[label]`: a document is refused with them, so only a preview shows that. Data
     * that holds no value or blank is returned as it is, without reading anything.
     */
    fun fill(templateId: TemplateId, variantKey: VariantKey, at: CatalogReleaseRef, data: ObjectNode): FilledLetter {
        if (!holdsTextNodes(data)) return FilledLetter(data, emptyList(), emptyList())
        return asSystem(templateId.tenantKey) {
            val site = site(templateId, variantKey, at)

            @Suppress("UNCHECKED_CAST")
            val values = mapper.convertValue(data, Map::class.java) as Map<String, Any?>
            // What the values read: the data as the document renders it, with the contract's defaults.
            val given = site.withDefaults(values)
            val fields = site.fields().flatMap { field -> TextFields.valuesAt(values, field.dataPath).map { (path, value) -> Triple(field, path, value) } }
                .filter { (_, _, value) -> holdsTextNodes(mapper.valueToTree(value)) }
            if (fields.isEmpty()) return@asSystem FilledLetter(data, emptyList(), emptyList())
            if (!available(templateId.tenantKey)) {
                // Nothing is read, so each value and blank prints as its label, as one not filled in does:
                // a preview still renders, and a document is refused with the one problem.
                val labelled = fields.fold<Triple<TextFields.Field, String, Any?>, Any?>(values) { result, (_, dataPath, value) ->
                    (value as? Map<*, *>)?.let { replaceAt(result, steps(dataPath), asLabels(it)) } ?: result
                }
                val problem = TextProblem(fields.first().second, null, "This letter holds a standard text, but standard texts are off for this tenant", ValidationCode.STANDARD_TEXTS_UNAVAILABLE)
                return@asSystem FilledLetter(mapper.valueToTree(labelled), emptyList(), listOf(problem))
            }
            val uses = mutableListOf<TextUse>()
            val problems = mutableListOf<TextProblem>()
            val replaced = jdbi.withHandle<Map<String, Any?>, Exception> { handle ->
                val reading = Reading(handle, site)
                var result: Any? = values
                fields.forEach { (field, dataPath, value) ->
                    val doc = value as? Map<*, *> ?: return@forEach
                    TextFields.usedTextsIn(doc).forEach { uses += TextUse(dataPath, it.catalog, it.text) }
                    val filler = Filler(reading, field.offer?.roles.orEmpty(), dataPath, given, site.culture, problems)
                    result = replaceAt(result, steps(dataPath), filler.doc(doc))
                }
                @Suppress("UNCHECKED_CAST")
                result as Map<String, Any?>
            }
            FilledLetter(mapper.valueToTree(replaced), uses, problems)
        }
    }

    /** What is read once per template, variant and version. */
    private inner class Site(
        val templateId: TemplateId,
        val at: CatalogReleaseRef,
        /** The contract's field view (contract ADR 0009 part 3b); null without a contract. */
        val view: Map<String, Any?>?,
        val language: String,
        /** The variant's attributes, which pick a text's wording with [language]. */
        val attributes: Map<String, String>,
        val culture: RenderCulture,
        /** The contract's fields, whose defaults a document renders with; null without a contract. */
        private val contractFields: FieldView?,
    ) {
        /** [data] as a document renders it: with the contract's defaults where it leaves a field out. */
        fun withDefaults(data: Map<String, Any?>): Map<String, Any?> {
            val fields = contractFields ?: return data

            @Suppress("UNCHECKED_CAST")
            return mapper.convertValue(schemaValidator.applyDefaults(fields, mapper.valueToTree<ObjectNode>(data)), Map::class.java) as Map<String, Any?>
        }

        /** Its rich-text fields that hold the values of texts. */
        fun fields(): List<TextFields.Field> = view?.let { TextFields.inSchema(it) }.orEmpty().filter { it.isRichText }

        /** [text]'s wording for this letter (rule 6); null when it has none, and is then not offered. */
        fun wordingOf(text: TextResource): TextAlternative? = TextFields.pick(text.alternatives, language, attributes)
    }

    /** One catalog a field takes texts from: [alias] null for the template's own. */
    private data class Source(val catalog: CatalogId, val alias: String?)

    /** The catalog versions an offer reaches, by version id, the template's own first; and what each of its sources selects in them. */
    private class Reach(val catalogs: Map<UUID, Source>, val selections: List<TextSelection>)

    /** Reads on one open [handle]. */
    private inner class Reading(private val handle: Handle, site: Site) {
        private val own: ContentVersion = handle.versionIn(site.at.catalog, site.at)
        private val declared = VisibleVersions.declaredBy(handle, own).filter { it.alias != null }.associateBy { it.alias!! }
        private val read = mutableMapOf<Pair<String?, String>, Text?>()

        /**
         * What [offer] reaches (rule 2): each source's catalog versions, the template's own for a
         * source without a catalog, the one its alias declares, or for `*` the own and every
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

        /** Text [key] of the catalog [alias] names (null for the template's own), at the version the template's catalog pins. */
        fun text(alias: String?, key: String): Text? = read.getOrPut(alias to key) {
            val version = if (alias == null) own else declared[alias]?.let { ContentVersion(it.catalog, it.versionId) }
            version?.let { texts.byKeys(handle, it, listOf(key))[key] }
        }
    }

    /** [doc], one rich-text value, with each `value` and `blank` node in it printed as `[label]`. */
    private fun asLabels(doc: Map<*, *>): Map<String, Any?> {
        fun nodes(nodes: List<*>): List<Any?> = nodes.map { node ->
            val map = node as? Map<*, *> ?: return@map node
            when (map["type"]) {
                TextFields.VALUE, TextFields.BLANK -> {
                    val attrs = map["attrs"] as? Map<*, *>
                    val label = attrs?.get("label") as? String ?: attrs?.get("id") as? String ?: ""
                    textNode("[$label]", map["marks"] as? List<*>)
                }

                else -> if (map["content"] is List<*>) LinkedHashMap(map).apply { put("content", nodes(map["content"] as List<*>)) } else node
            }
        }

        @Suppress("UNCHECKED_CAST")
        return LinkedHashMap(doc as Map<String, Any?>).apply { put("content", nodes(doc["content"] as? List<*> ?: emptyList<Any?>())) }
    }

    /**
     * Fills the `value` nodes of one rich-text value at [dataPath] (rule 4): each text read at the
     * pinned version, each placeholder's role found by [roles], the field's bindings, and its
     * expression read from what that finds. What keeps it from being generated goes in [problems].
     */
    private class Filler(
        private val reading: Reading,
        private val roles: Map<String, String>,
        private val dataPath: String,
        private val data: Map<String, Any?>,
        private val culture: RenderCulture,
        private val problems: MutableList<TextProblem>,
    ) {
        private val parent = steps(dataPath).dropLast(1)
        private val found = mutableMapOf<String, Any?>()

        fun doc(doc: Map<*, *>): Map<String, Any?> {
            @Suppress("UNCHECKED_CAST")
            return LinkedHashMap(doc as Map<String, Any?>).apply { put("content", nodes(doc["content"] as? List<*> ?: emptyList<Any?>())) }
        }

        private fun nodes(nodes: List<*>): List<Any?> = nodes.flatMap { node ->
            val map = node as? Map<*, *> ?: return@flatMap listOf(node)
            when (map["type"]) {
                TextFields.VALUE -> listOfNotNull(value(map))

                TextFields.BLANK -> {
                    val label = (map["attrs"] as? Map<*, *>)?.get("label") as? String ?: ""
                    problems += TextProblem(dataPath, null, "'$dataPath' still has the blank '$label': replace it with words", ValidationCode.TEXT_BLANK_UNFILLED)
                    listOf(textNode("[$label]", map["marks"] as? List<*>))
                }

                else -> if (map["content"] is List<*>) listOf(LinkedHashMap(map).apply { put("content", nodes(map["content"] as List<*>)) }) else listOf(node)
            }
        }

        /** What [node], a `value` node, prints: a text node, or null for nothing. */
        private fun value(node: Map<*, *>): Map<String, Any?>? {
            val attrs = node["attrs"] as? Map<*, *>
            val key = attrs?.get("text") as? String
            val alias = attrs?.get("catalog") as? String
            val id = attrs?.get("id") as? String
            val label = attrs?.get("label") as? String ?: id.orEmpty()
            val named = alias?.let { "'$key' of catalog '$it'" } ?: "'$key'"
            val marks = node["marks"] as? List<*>
            fun unknown(why: String): Map<String, Any?> {
                problems += TextProblem(dataPath, key, "'$dataPath': the value '$label' of the standard text $named cannot be filled in: $why", ValidationCode.TEXT_VALUE_UNKNOWN)
                return textNode("[$label]", marks)
            }
            if (key == null || id == null) return unknown("it names no text or no placeholder")
            val text = reading.text(alias, key) ?: return unknown("this release has no such text")
            val placeholder = text.resource.placeholders.firstOrNull { it.id == id } ?: return unknown("the text has no placeholder '$id'")
            val role = placeholder.role ?: return unknown("'$id' is a blank of the text, not a value")
            val expression = placeholder.expression ?: return unknown("'$id' has no expression")
            val binding = roles[role] ?: return unknown("this field does not bind the text's role '$role'")
            val source = found.getOrPut(role) { StandardTextFilling.role(binding, data, parent, culture) }
            return when (val result = StandardTextFilling.value(expression, placeholder.format, placeholder.optional == true, source, culture)) {
                is PlaceholderValue.Found -> textNode(result.text, marks)

                PlaceholderValue.Empty -> null

                PlaceholderValue.Missing -> {
                    problems += TextProblem(dataPath, key, "'$dataPath': the standard text $named needs a value for '$label', and the data gives none", ValidationCode.TEXT_VALUE_MISSING)
                    textNode("[$label]", marks)
                }
            }
        }
    }

    /**
     * What a field's bindings can give, from the contract alone (rule 3): a role [roles] does not bind
     * cannot be given, nor a plain path its bound object's schema lacks. A longer expression, or an
     * object the schema does not describe, is judged by running it.
     */
    private class Mapping(private val view: Map<String, Any?>?, schemaPath: String, val roles: Map<String, String>) {
        private val parent = TextFields.parse(schemaPath).dropLast(1)

        /** Whether [placeholder]'s role is bound and its expression can find something there. */
        fun mappable(placeholder: TextPlaceholder): Boolean {
            val binding = roles[placeholder.role] ?: return false
            val expression = placeholder.expression ?: return false
            val bound = boundSchema(binding) ?: return true
            val path = plainPath(expression) ?: return true
            return !absent(bound, path)
        }

        /** The schema of what [binding] finds, when it is a plain path the contract describes. */
        private fun boundSchema(binding: String): Map<String, Any?>? {
            val view = view ?: return null
            val trimmed = binding.trim()
            val (start, rest) = when {
                trimmed == "$$" -> emptyList<String>() to ""
                trimmed.startsWith("$$.") -> emptyList<String>() to trimmed.removePrefix("$$.")
                else -> parent to trimmed
            }
            val path = if (rest.isEmpty()) emptyList() else plainPath(rest) ?: return null
            val at = schemaAt(view, start) ?: return null
            return schemaAt(at, path)
        }

        /** The schema at [steps] from [schema]: a name through `properties`, `[]` through `items`. */
        @Suppress("UNCHECKED_CAST")
        private fun schemaAt(schema: Map<String, Any?>, steps: List<String>): Map<String, Any?>? {
            var at: Map<String, Any?> = schema
            for (step in steps) {
                at = (if (step == "[]") at["items"] else (at["properties"] as? Map<String, Any?>)?.get(step)) as? Map<String, Any?> ?: return null
            }
            return at
        }

        /**
         * Whether [schema] says there is nothing at [steps]: an object on the way lists its
         * properties, and the next name is not among them. An object that lists none says nothing.
         */
        @Suppress("UNCHECKED_CAST")
        private fun absent(schema: Map<String, Any?>, steps: List<String>): Boolean {
            var at: Map<String, Any?> = schema
            for (step in steps) {
                val properties = at["properties"] as? Map<String, Any?> ?: return false
                at = properties[step] as? Map<String, Any?> ?: return true
            }
            return false
        }

        private fun plainPath(expression: String): List<String>? = expression.trim().takeIf { PLAIN_PATH.matches(it) }?.split('.')
    }

    private fun statusOf(placeholder: TextPlaceholder?, id: String, mapping: Mapping, field: String, data: Map<String, Any?>, culture: RenderCulture): OfferedPlaceholder {
        if (placeholder == null || placeholder.isBlank) return OfferedPlaceholder(id, placeholder?.label ?: id, PlaceholderStatus.BLANK)
        if (!mapping.mappable(placeholder)) return OfferedPlaceholder(id, placeholder.label, PlaceholderStatus.UNMAPPED)
        val binding = checkNotNull(mapping.roles[placeholder.role])
        val source = StandardTextFilling.role(binding, data, steps(field).dropLast(1), culture)
        return when (val result = StandardTextFilling.value(checkNotNull(placeholder.expression), placeholder.format, placeholder.optional == true, source, culture)) {
            is PlaceholderValue.Found -> OfferedPlaceholder(id, placeholder.label, PlaceholderStatus.FOUND, result.text)
            PlaceholderValue.Empty -> OfferedPlaceholder(id, placeholder.label, PlaceholderStatus.FOUND, "")
            PlaceholderValue.Missing -> OfferedPlaceholder(id, placeholder.label, PlaceholderStatus.MISSING)
        }
    }

    private fun site(templateId: TemplateId, variantKey: VariantKey, at: CatalogReleaseRef): Site {
        val contract = ResolveDataContract(templateId, catalogVersion = at).query()?.contract

        @Suppress("UNCHECKED_CAST")
        val view = contract?.let { mapper.convertValue(it.fields.node, Map::class.java) as Map<String, Any?> }
        val attributes = GetVariant(VariantId(variantKey, templateId), catalogVersion = at).query()?.attributes.orEmpty()
        val tenant = checkNotNull(GetTenant(templateId.tenantKey).query()) { "Tenant ${templateId.tenantKey} not found" }
        return Site(templateId, at, view, localeResolver.resolve(tenant, attributes), attributes, localeResolver.resolveCulture(tenant, attributes), contract?.fields)
    }

    private fun <T> asSystem(tenantKey: TenantKey, block: () -> T): T = SecurityContext.runWithPrincipal(SystemUser.principalForTenant(tenantKey)) { block() }

    companion object {
        private val LIST_POSITION = Regex("""\[\d+]""")

        /** A path of plain names, `applicant.name`: what the contract alone can judge. */
        private val PLAIN_PATH = Regex("""^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*$""")

        /** [dataPath] (`decisions[1].note`) as the contract names the field (`decisions[].note`). */
        fun inSchema(dataPath: String): String = dataPath.replace(LIST_POSITION, "[]")

        /** What [target], a generation target of [catalog], renders: its release, or the draft it follows. */
        fun at(catalog: CatalogId, target: GenerationTarget): CatalogReleaseRef = target.draft?.let { CatalogReleaseRef(catalog, DraftRef.Id(it.draftId)) }
            ?: CatalogReleaseRef(catalog, DraftRef.Released(checkNotNull(target.releaseVersion) { "A target is a release or a draft" }))

        /** What [request] is bound to: its release, or its draft. */
        fun at(request: DocumentGenerationRequest): CatalogReleaseRef = request.releaseVersion?.let { CatalogReleaseRef(request.catalogId, DraftRef.Released(it)) }
            ?: request.draftId?.let { CatalogReleaseRef(request.catalogId, DraftRef.Id(it)) }
            ?: error("A request bound to neither a release nor a draft predates 2.0")

        /**
         * [content], a text's wording (`text-content-v1`), as blocks for a field: each placeholder a
         * `value` node naming text [key] of catalog [alias], or a `blank` node where [statuses] says
         * it cannot be filled; the marks of the placeholder kept.
         */
        fun forField(content: Map<String, Any?>, key: String, alias: String?, statuses: Map<String, OfferedPlaceholder>): List<Any?> {
            fun convert(node: Any?): Any? {
                val map = node as? Map<*, *> ?: return node
                if (map["type"] == TextFields.FIELD) {
                    val id = (map["attrs"] as? Map<*, *>)?.get("id") as? String ?: ""
                    val status = statuses[id]
                    val label = status?.label ?: id
                    val blank = status == null || status.status == PlaceholderStatus.UNMAPPED || status.status == PlaceholderStatus.BLANK
                    return buildMap {
                        put("type", if (blank) TextFields.BLANK else TextFields.VALUE)
                        put(
                            "attrs",
                            if (blank) {
                                mapOf("label" to label)
                            } else {
                                buildMap {
                                    put("text", key)
                                    alias?.let { put("catalog", it) }
                                    put("id", id)
                                    put("label", label)
                                }
                            },
                        )
                        (map["marks"] as? List<*>)?.takeIf { it.isNotEmpty() }?.let { put("marks", it) }
                    }
                }
                val children = map["content"] as? List<*> ?: return map
                return LinkedHashMap(map).apply { put("content", children.map(::convert)) }
            }
            return (content["content"] as? List<*>).orEmpty().map(::convert)
        }

        /**
         * A cheap prefilter: whether [data] holds a `value` or `blank` node anywhere, or a document that
         * says which texts it used. Business data is never judged from this alone.
         */
        fun holdsTextNodes(data: JsonNode?): Boolean {
            if (data == null) return false
            if (data.isObject) {
                val type = data.get("type")?.takeIf { it.isString }?.asString()
                if (type == TextFields.VALUE || type == TextFields.BLANK) return true
                if (type == "doc" && data.get("attrs")?.get("texts") != null) return true
            }
            return (data.isObject || data.isArray) && data.any { holdsTextNodes(it) }
        }

        /** A text node of [text], with [marks] when there are any. */
        private fun textNode(text: String, marks: List<*>?): Map<String, Any?> = buildMap {
            put("type", "text")
            put("text", text)
            marks?.takeIf { it.isNotEmpty() }?.let { put("marks", it) }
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
