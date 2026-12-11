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
import app.epistola.suite.texts.TextOffer
import app.epistola.suite.texts.TextOptionsReader
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.validate
import org.springframework.stereotype.Component

/**
 * What one rich-text [field] of a template offers (ADR 0059, docs/standard-texts.md): the placeholders
 * a person may insert and the standard texts it offers, in the release and variant a generation
 * request with the same selection renders. With [data], each placeholder carries its value. A caller
 * lets a person pick a text, edit it, and send it as the field's data.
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
) : Query<TextOptions>,
    RequiresPermission {
    // Asked on the way to generating a document, by whoever may generate it.
    override val permission get() = Permission.DOCUMENT_GENERATE
    override val tenantKey get() = catalog.tenantKey

    init {
        validate("field", field.isNotBlank() && field.length <= FIELD_MAX_LENGTH, ValidationCode.TEXT_FIELD_INVALID) { "field must be 1 to $FIELD_MAX_LENGTH characters" }
    }

    companion object {
        const val FIELD_MAX_LENGTH = 500
    }
}

/**
 * What [GetTextOptions] answers: the [release] it read (null for a draft an environment follows), the
 * variant and its [language], the [placeholders] a person may insert and the [texts] offered.
 */
data class TextOptions(
    val release: String?,
    val variantKey: VariantKey,
    val language: String,
    val placeholders: List<TextOffer.Placeholder>,
    val texts: List<TextOffer.Text>,
)

@Component
class GetTextOptionsHandler(
    private val targets: ReleaseTargetResolver,
    private val reader: TextOptionsReader,
) : QueryHandler<GetTextOptions, TextOptions> {
    override fun handle(query: GetTextOptions): TextOptions {
        reader.requireAvailable(query.tenantKey)
        val target = targets.resolveForGeneration(query.catalog, query.templateKey, query.variantKey, query.criteria, query.environmentKey, query.versionRange)
        val at = target.draft?.let { CatalogReleaseRef(query.catalog, DraftRef.Id(it.draftId)) }
            ?: CatalogReleaseRef(query.catalog, DraftRef.Released(checkNotNull(target.releaseVersion)))
        return reader.read(TemplateId(query.templateKey, query.catalog), target.variantKey, at, target.releaseVersion, query.field, query.data)
    }
}
