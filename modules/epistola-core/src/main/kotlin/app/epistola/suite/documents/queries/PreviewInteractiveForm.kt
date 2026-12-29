// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.queries

import app.epistola.generation.expression.ExpressionLimitException
import app.epistola.generation.pdf.ImageDecodeBudgetException
import app.epistola.generation.pdf.ImageRenderException
import app.epistola.generation.pdf.RenderLimitExceededException
import app.epistola.generation.pdf.UnrenderableCharacterException
import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.documents.interactive.BoundDataContract
import app.epistola.suite.documents.interactive.FormOutcome
import app.epistola.suite.documents.interactive.InteractiveFormLinks
import app.epistola.suite.documents.interactive.InteractiveFormPreview
import app.epistola.suite.documents.interactive.InteractiveForms
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.preview.PreviewDataHandling
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.SystemInternal
import app.epistola.suite.templates.validation.TemplateDataAnalysis
import org.jdbi.v3.core.Jdbi
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.node.ObjectNode

/** What a preview on a form came to. */
sealed interface FormPreviewOutcome {
    /**
     * The PDF, with the preview watermark: as a worker would render it, or, when data is still [missing],
     * with the places that need it marked. [missing] names it by JSON Pointer; null for data that can be submitted.
     */
    class Rendered(val pdf: ByteArray, val missing: List<String>?) : FormPreviewOutcome

    /** The data has values the contract refuses, [wrong], and what is [missing] besides. Nothing was rendered. */
    data class Invalid(val wrong: TemplateDataAnalysis, val missing: List<String>) : FormPreviewOutcome

    /** No document can be made from this data: it costs too much to render, or holds what cannot be. */
    data object Unrenderable : FormPreviewOutcome

    /** The render ran out of time. That may be the node rather than the data, about which it says nothing. */
    data object TimedOut : FormPreviewOutcome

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
        val checked = preview.checking(form.request) { check(form.request, query.data) } ?: return FormPreviewOutcome.Limited
        // Here, before it counts as one of the form's renders.
        checked.refused?.let { return it }
        val missing = checked.missing
        val pdf = try {
            preview.render(form.request, query.data, MARK_MISSING.takeIf { missing != null })
        } catch (refused: RuntimeException) {
            if (!refused.isAboutTheDocument()) throw refused
            if (refused.ranOutOfTime()) {
                log.info("Interactive form preview ran out of time request={}", query.requestId)
                return FormPreviewOutcome.TimedOut
            }
            log.info("Interactive form preview cannot be rendered request={} reason={}", query.requestId, refused.javaClass.simpleName)
            return FormPreviewOutcome.Unrenderable
        }
        return if (pdf == null) FormPreviewOutcome.Limited else FormPreviewOutcome.Rendered(pdf, missing)
    }

    private fun check(request: DocumentGenerationRequest, data: ObjectNode): Checked {
        val contract = boundContract.of(request)
        if (boundContract.analyze(contract, data).valid) return Checked(missing = null, refused = null)
        val missing = boundContract.missing(contract, data)
        return Checked(missing, boundContract.refusal(contract, data, MARK_MISSING)?.let { FormPreviewOutcome.Invalid(it, missing) })
    }

    /** What the data still lacks, null when it can be submitted, and the refusal when it holds a wrong value. */
    private class Checked(val missing: List<String>?, val refused: FormPreviewOutcome.Invalid?)

    /** A refusal by the renderer, which generating the document would meet too; anything else is a fault of ours. */
    private fun RuntimeException.isAboutTheDocument(): Boolean = when (this) {
        is ExpressionLimitException, is RenderLimitExceededException, is ImageRenderException, is ImageDecodeBudgetException, is UnrenderableCharacterException -> true
        else -> false
    }

    private fun RuntimeException.ranOutOfTime(): Boolean = (this as? RenderLimitExceededException)?.timedOut == true || (this as? ExpressionLimitException)?.timedOut == true

    private val log = LoggerFactory.getLogger(javaClass)

    private companion object {
        val MARK_MISSING = PreviewDataHandling(markMissing = true)
    }
}
