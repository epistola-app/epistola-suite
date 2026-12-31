// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.generation.release.ReleaseTargetResolver
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.templates.services.VariantSelectionCriteria
import app.epistola.suite.texts.StandardTexts
import app.epistola.suite.texts.TextOption
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.validate
import org.springframework.stereotype.Component

/**
 * The standard texts one rich-text [field] of a template offers (ADR 0059, docs/standard-texts.md),
 * in the release and variant a generation request with the same selection renders, each filled in
 * from [data] with its values marked. Narrowed to texts carrying every one of [tags] and holding
 * [query] in their name or description; at most [limit], by name. A caller lets a person pick a
 * text, edit it, and send its block as part of the field's value.
 */
data class GetTextOptions(
    val catalog: CatalogId,
    val templateKey: TemplateKey,
    /** The field by its place in the data, list positions given: `decision.explanation`, `decisions[1].note`. */
    val field: String,
    val variantKey: VariantKey? = null,
    val criteria: VariantSelectionCriteria? = null,
    val versionRange: String? = null,
    val environmentKey: EnvironmentKey? = null,
    val data: Map<String, Any?>? = null,
    val tags: List<String> = emptyList(),
    val query: String? = null,
    val limit: Int = DEFAULT_LIMIT,
) : Query<TextOptions>,
    RequiresPermission {
    // Asked on the way to generating a document, by whoever may generate it.
    override val permission get() = Permission.DOCUMENT_GENERATE
    override val tenantKey get() = catalog.tenantKey

    init {
        validate("field", field.isNotBlank() && field.length <= FIELD_MAX_LENGTH, ValidationCode.TEXT_FIELD_INVALID) { "field must be 1 to $FIELD_MAX_LENGTH characters" }
        validate("tags", tags.size <= MAX_TAGS && tags.all { it.isNotBlank() && it.length <= TAG_MAX_LENGTH }, ValidationCode.TEXT_FIELD_INVALID) {
            "at most $MAX_TAGS tags of 1 to $TAG_MAX_LENGTH characters"
        }
        validate("query", query == null || query.length <= QUERY_MAX_LENGTH, ValidationCode.TEXT_FIELD_INVALID) { "query is at most $QUERY_MAX_LENGTH characters" }
        validate("limit", limit in 1..MAX_LIMIT, ValidationCode.TEXT_FIELD_INVALID) { "limit must be 1 to $MAX_LIMIT" }
    }

    companion object {
        const val FIELD_MAX_LENGTH = 500
        const val MAX_TAGS = 50
        const val TAG_MAX_LENGTH = 50
        const val QUERY_MAX_LENGTH = 100
        const val DEFAULT_LIMIT = 100
        const val MAX_LIMIT = 500
    }
}

/**
 * What [GetTextOptions] answers: the [release] it read (null for a draft an environment follows), the
 * variant and its [language], how many texts the field offers ([total]), and at most the limit of
 * them ([texts]).
 */
data class TextOptions(
    val release: String?,
    val variantKey: VariantKey,
    val language: String,
    val total: Int,
    val texts: List<TextOption>,
)

@Component
class GetTextOptionsHandler(
    private val targets: ReleaseTargetResolver,
    private val standardTexts: StandardTexts,
) : QueryHandler<GetTextOptions, TextOptions> {
    override fun handle(query: GetTextOptions): TextOptions {
        standardTexts.requireAvailable(query.tenantKey)
        val target = targets.resolveForGeneration(query.catalog, query.templateKey, query.variantKey, query.criteria, query.environmentKey, query.versionRange)
        val at = target.draft?.let { CatalogReleaseRef(query.catalog, DraftRef.Id(it.draftId)) }
            ?: CatalogReleaseRef(query.catalog, DraftRef.Released(checkNotNull(target.releaseVersion)))
        val offered = standardTexts.offered(TemplateId(query.templateKey, query.catalog), target.variantKey, at, query.field, query.data, query.tags, query.query, query.limit)
        return TextOptions(target.releaseVersion, target.variantKey, offered.language, offered.total, offered.texts)
    }
}
