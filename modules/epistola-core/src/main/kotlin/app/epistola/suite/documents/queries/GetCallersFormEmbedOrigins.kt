// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.queries

import app.epistola.suite.documents.DocumentVisibility
import app.epistola.suite.documents.interactive.InteractiveGenerationProperties
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryHandler
import app.epistola.suite.security.RequiresAuthentication
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component

/**
 * The origins whose pages may show the forms of requests the caller makes now (#1746), for the caller to
 * read before anybody needs a form: what [GetFormEmbedOrigins] gives for such a request. None for a
 * caller without an application.
 *
 * Read from the principal, so a caller learns of no application but its own.
 */
data object GetCallersFormEmbedOrigins :
    Query<List<String>>,
    RequiresAuthentication

@Component
class GetCallersFormEmbedOriginsHandler(
    private val jdbi: Jdbi,
    private val properties: InteractiveGenerationProperties,
) : QueryHandler<GetCallersFormEmbedOrigins, List<String>> {
    override fun handle(query: GetCallersFormEmbedOrigins): List<String> {
        if (!properties.formsMayBeFramed) return emptyList()
        val application = DocumentVisibility.submittingApplication() ?: return emptyList()
        return jdbi.withHandle<List<String>, Exception> { handle ->
            handle.createQuery("SELECT UNNEST(allowed_embed_origins) FROM applications WHERE id = :id")
                .bind("id", application)
                .mapTo(String::class.java)
                .list()
                .filter(properties::mayShowForms)
        }
    }
}
