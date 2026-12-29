// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.queries

import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.documents.interactive.BoundDataContract
import app.epistola.suite.documents.interactive.FormOutcome
import app.epistola.suite.documents.interactive.InteractiveFormLinks
import app.epistola.suite.documents.interactive.InteractiveFormPreview
import app.epistola.suite.documents.interactive.InteractiveForms
import app.epistola.suite.documents.preview.PreviewDataHandling
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.SystemInternal
import app.epistola.suite.templates.validation.TemplateDataAnalysis
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.node.ObjectNode

/** What a preview on a form came to. */
sealed interface FormPreviewOutcome {
    /**
     * The PDF, with the preview watermark: as a worker would render it, or, when [incomplete], with what
     * is still missing marked in it.
     */
    class Rendered(val pdf: ByteArray, val incomplete: Boolean) : FormPreviewOutcome

    /** The data has values the contract refuses: which ones, not what is still missing. Nothing was rendered. */
    data class Invalid(val analysis: TemplateDataAnalysis) : FormPreviewOutcome

    /** This form is over its preview limits; try again shortly. */
    data object Limited : FormPreviewOutcome

    /** The form can no longer be filled in. */
    data class Closed(val outcome: FormOutcome) : FormPreviewOutcome
}

/**
 * A preview of the document [data] on [requestId]'s form would make, for a person holding [session]
 * (contract ADR 0011). Data that can be submitted renders as submitting it would; while data is missing,
 * the preview marks where. A wrong value is not rendered. Null when the session is not a live session on this form.
 *
 * [SystemInternal]: the session is the authority, as for [GetInteractiveForm].
 */
data class PreviewInteractiveForm(val requestId: GenerationRequestKey, val session: String, val data: ObjectNode) :
    Query<FormPreviewOutcome?>,
    SystemInternal {
    override fun toString(): String = "PreviewInteractiveForm(requestId=$requestId, session=***)"
}

@Component
class PreviewInteractiveFormHandler(
    private val jdbi: Jdbi,
    private val forms: InteractiveForms,
    private val links: InteractiveFormLinks,
    private val boundContract: BoundDataContract,
    private val preview: InteractiveFormPreview,
) : QueryHandler<PreviewInteractiveForm, FormPreviewOutcome?> {
    override fun handle(query: PreviewInteractiveForm): FormPreviewOutcome? {
        if (!links.isSession(query.requestId, query.session)) return null
        val form = jdbi.withHandle<_, Exception> { forms.find(it, query.requestId) } ?: return null
        form.outcome?.let { return FormPreviewOutcome.Closed(it) }
        val contract = boundContract.of(form.request)
        val incomplete = !boundContract.analyze(contract, query.data).valid
        // Here, before the preview counts against the form's limits.
        if (incomplete) boundContract.refusal(contract, query.data, MARK_MISSING)?.let { return FormPreviewOutcome.Invalid(it) }
        val pdf = preview.render(form.request, query.data, MARK_MISSING.takeIf { incomplete }) ?: return FormPreviewOutcome.Limited
        return FormPreviewOutcome.Rendered(pdf, incomplete)
    }

    private companion object {
        val MARK_MISSING = PreviewDataHandling(markMissing = true)
    }
}
