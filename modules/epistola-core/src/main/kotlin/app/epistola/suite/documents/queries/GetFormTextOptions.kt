// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.queries

import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.documents.interactive.FormOutcome
import app.epistola.suite.documents.interactive.InteractiveFormLinks
import app.epistola.suite.documents.interactive.InteractiveForms
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.SystemInternal
import app.epistola.suite.security.SystemUser
import app.epistola.suite.texts.StandardTexts
import app.epistola.suite.texts.queries.GetTextOptions
import app.epistola.suite.texts.queries.TextOptions
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.validate
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/** What asking a form for the texts of one of its fields came to. */
sealed interface FormTextOptionsOutcome {
    /** What the field offers, for the data the person has filled in so far. */
    data class Offered(val options: TextOptions) : FormTextOptionsOutcome

    /** The form can no longer be filled in. */
    data class Closed(val outcome: FormOutcome) : FormTextOptionsOutcome
}

/**
 * What rich-text [field] offers on [requestId]'s form (docs/standard-texts.md), for a person
 * holding [session], in the release or draft the request was bound to (contract ADR 0011: never
 * resolved again), each text filled in from [data]: at most [GetTextOptions.MAX_LIMIT], since the
 * form offers them all in one menu. Null when the session is not a live session on this form.
 *
 * [SystemInternal]: the session is the authority, as for [PreviewInteractiveForm]; the texts are
 * read as the tenant's system user, as the form's contract is.
 */
data class GetFormTextOptions(
    val requestId: GenerationRequestKey,
    val session: String,
    val field: String,
    val data: Map<String, Any?>,
) : Query<FormTextOptionsOutcome?>,
    SystemInternal {
    init {
        validate("field", field.isNotBlank() && field.length <= GetTextOptions.FIELD_MAX_LENGTH, ValidationCode.TEXT_FIELD_INVALID) {
            "field must be 1 to ${GetTextOptions.FIELD_MAX_LENGTH} characters"
        }
    }

    override fun toString(): String = "GetFormTextOptions(requestId=$requestId, session=***, field=$field)"
}

@Component
class GetFormTextOptionsHandler(
    private val jdbi: Jdbi,
    private val forms: InteractiveForms,
    private val links: InteractiveFormLinks,
    private val standardTexts: StandardTexts,
) : QueryHandler<GetFormTextOptions, FormTextOptionsOutcome?> {
    override fun handle(query: GetFormTextOptions): FormTextOptionsOutcome? {
        if (!links.isSession(query.requestId, query.session)) return null
        val form = jdbi.withHandle<_, Exception> { forms.find(it, query.requestId) } ?: return null
        form.outcome?.let { return FormTextOptionsOutcome.Closed(it) }
        val request = form.request
        val at = request.releaseVersion?.let { CatalogReleaseRef(request.catalogId, DraftRef.Released(it)) }
            ?: request.draftId?.let { CatalogReleaseRef(request.catalogId, DraftRef.Id(it)) }
            ?: error("A request bound to neither a release nor a draft predates 2.0 and has no form")
        return SecurityContext.runWithPrincipal(SystemUser.principalForTenant(request.tenantKey)) {
            standardTexts.requireAvailable(request.tenantKey)
            val offered = standardTexts.offered(TemplateId(request.templateKey, request.catalogId), request.variantKey, at, query.field, query.data, limit = GetTextOptions.MAX_LIMIT)
            FormTextOptionsOutcome.Offered(TextOptions(request.releaseVersion, request.variantKey, offered.language, offered.total, offered.texts))
        }
    }
}
