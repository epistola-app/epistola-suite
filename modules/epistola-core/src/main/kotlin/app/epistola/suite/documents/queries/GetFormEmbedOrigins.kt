// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.queries

import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.documents.interactive.InteractiveFormLinks
import app.epistola.suite.documents.interactive.InteractiveGenerationProperties
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.SystemInternal
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * The origins whose pages may show [requestId]'s form in a frame (#1746): those of the application
 * that made the request, as they are set now and as far as this installation lets them
 * ([InteractiveGenerationProperties]). None for a request made without an application.
 *
 * [proof] is a session on the form, or the guard its page carries; empty without either, as for a
 * form that does not exist. So what the page answers never tells which request ids exist. The guard
 * counts because it outlives the session: a person whose session ran out while the form was open in a
 * frame must still be able to read that.
 *
 * [SystemInternal]: as for [GetInteractiveForm], the person has no principal.
 */
data class GetFormEmbedOrigins(val requestId: GenerationRequestKey, val proof: String) :
    Query<List<String>>,
    SystemInternal {
    override fun toString(): String = "GetFormEmbedOrigins(requestId=$requestId, proof=***)"
}

@Component
class GetFormEmbedOriginsHandler(
    private val jdbi: Jdbi,
    private val links: InteractiveFormLinks,
    private val properties: InteractiveGenerationProperties,
) : QueryHandler<GetFormEmbedOrigins, List<String>> {
    override fun handle(query: GetFormEmbedOrigins): List<String> {
        if (!properties.formsMayBeFramed) return emptyList()
        if (!links.isSession(query.requestId, query.proof) && !links.isFormGuard(query.requestId, query.proof)) return emptyList()
        return jdbi.withHandle<List<String>, Exception> { handle ->
            handle.createQuery(
                """
                SELECT UNNEST(a.allowed_embed_origins)
                FROM generation_request_interactions i
                JOIN document_generation_requests r ON r.id = i.request_id AND r.created_at = i.created_at
                JOIN applications a ON a.tenant_key = r.tenant_key AND a.id = r.application_id
                WHERE i.request_id = :requestId
                """,
            )
                .bind("requestId", query.requestId)
                .mapTo(String::class.java)
                .list()
                .filter(properties::mayShowForms)
        }
    }
}
