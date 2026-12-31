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
import tools.jackson.databind.ObjectMapper

/**
 * How much data the form of [requestId] was opened with, or null when there is no such form or [session]
 * is not one of it. Unlike [GetInteractiveForm] it checks nothing of that data, so it can be asked
 * before what limits a form's checks.
 */
data class GetInteractiveFormSize(val requestId: GenerationRequestKey, val session: String) :
    Query<InteractiveFormSize?>,
    SystemInternal {
    override fun toString(): String = "GetInteractiveFormSize(requestId=$requestId, session=***)"
}

/** The [bytes] of JSON the caller filled a form in with, and whether it still takes an answer. */
data class InteractiveFormSize(val bytes: Int, val open: Boolean)

@Component
class GetInteractiveFormSizeHandler(
    private val jdbi: Jdbi,
    private val forms: InteractiveForms,
    private val links: InteractiveFormLinks,
    private val objectMapper: ObjectMapper,
) : QueryHandler<GetInteractiveFormSize, InteractiveFormSize?> {
    override fun handle(query: GetInteractiveFormSize): InteractiveFormSize? {
        if (!links.isSession(query.requestId, query.session)) return null
        val form = jdbi.withHandle<_, Exception> { forms.find(it, query.requestId) } ?: return null
        return InteractiveFormSize(bytes = objectMapper.writeValueAsBytes(form.request.data).size, open = form.outcome == null)
    }
}
