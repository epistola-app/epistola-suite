// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.queries

import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.documents.interactive.InteractiveFormLinks
import app.epistola.suite.documents.interactive.InteractiveForms
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.SystemInternal
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * How [requestId]'s form ended, for a person whose session is over but who still has its page open:
 * [guard] is the value only that page carries ([InteractiveFormLinks.formGuard]). A session never
 * outlasts the form, so without this nobody is told that a form expired while it was open (#1746).
 * Null while the form is still open, and without the guard, as for a form that does not exist.
 *
 * [SystemInternal]: as for [GetInteractiveForm], the person has no principal.
 */
data class GetEndedForm(val requestId: GenerationRequestKey, val guard: String) :
    Query<InteractiveFormView.Closed?>,
    SystemInternal {
    override fun toString(): String = "GetEndedForm(requestId=$requestId, guard=***)"
}

@Component
class GetEndedFormHandler(
    private val jdbi: Jdbi,
    private val forms: InteractiveForms,
    private val links: InteractiveFormLinks,
) : QueryHandler<GetEndedForm, InteractiveFormView.Closed?> {
    override fun handle(query: GetEndedForm): InteractiveFormView.Closed? {
        if (!links.isFormGuard(query.requestId, query.guard)) return null
        return jdbi.withHandle<InteractiveFormView.Closed?, Exception> { handle ->
            val form = forms.find(handle, query.requestId) ?: return@withHandle null
            form.outcome?.let { InteractiveFormView.Closed(form.request.id, form.request.tenantKey, it, form.returnUrl, forms.pageLocale(handle, form)) }
        }
    }
}
