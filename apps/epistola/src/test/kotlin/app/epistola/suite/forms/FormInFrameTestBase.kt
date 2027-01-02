// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.forms

import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.documents.commands.CancelGenerationJob
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.model.RequestStatus
import app.epistola.suite.documents.queries.GetGenerationJob
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.time.EpistolaClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.test.web.server.LocalServerPort
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock

/** Asks for a form and opens it over real HTTP, with the headers a browser sends in a frame or for a page of its own. */
abstract class FormInFrameTestBase : BaseIntegrationTest() {

    @LocalServerPort
    private var port: Int = 0

    protected val objectMapper = ObjectMapper()
    private val http: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    protected fun assertFramedBy(response: HttpResponse<String>, origins: String) {
        assertThat(response.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("frame-ancestors $origins;", "script-src 'self'", "form-action 'self'")
        assertThat(response.headers().firstValue("X-Frame-Options")).isEmpty()
    }

    protected fun assertNotFramed(response: HttpResponse<String>) {
        assertThat(response.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("frame-ancestors 'none';")
        assertThat(response.headers().firstValue("X-Frame-Options")).hasValue("DENY")
    }

    protected fun forms(vararg embedOrigins: String, returnUrl: String = RETURN) = withMediator { FormsOfAnApplication(mediator, createTenant("Form in a frame").id, returnUrl, embedOrigins.toList()) }

    // The server's request threads run on the system clock: the link is issued on it too.
    protected fun FormsOfAnApplication.ask(locale: String? = null): DocumentGenerationRequest = runAs(caller) {
        EpistolaClock.withClock(Clock.systemUTC()) { request.copy(interactive = request.interactive!!.copy(locale = locale)).execute() }
    }

    protected fun DocumentGenerationRequest.path() = "/forms/${id.value}"
    protected fun DocumentGenerationRequest.link() = interactive!!.url!!.substringAfter("https://suite.test")
    protected fun status(request: DocumentGenerationRequest) = withMediator { GetGenerationJob(request.tenantKey, request.id).query()!!.request.status }

    protected fun HttpResponse<String>.cookie(): String = headers().firstValue("Set-Cookie").orElseThrow()
    protected fun HttpResponse<String>.session(): String = cookie().substringBefore(';')
    protected fun HttpResponse<String>.says(): JsonNode = objectMapper.readTree(body().substringAfter("id=\"form-embed\">").substringBefore("</script>"))
    protected fun HttpResponse<String>.message(): Map<String, String> = says().get("message").properties().associate { it.key to it.value.asString() }
    protected fun guardOf(page: HttpResponse<String>): String = Regex("""name="guard" value="([^"]+)"""").find(page.body())!!.groupValues[1]

    protected fun get(path: String, cookie: String? = null, inFrame: Boolean = false): HttpResponse<String> = send(path, cookie, inFrame, if (inFrame) "cross-site" else "none") { GET() }

    protected fun post(path: String, cookie: String, vararg fields: Pair<String, String>, inFrame: Boolean = false, site: String = "same-origin"): HttpResponse<String> = send(path, cookie, inFrame, site) {
        header("Content-Type", "application/x-www-form-urlencoded")
        POST(HttpRequest.BodyPublishers.ofString(fields.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }))
    }

    private fun send(path: String, cookie: String?, inFrame: Boolean, site: String, method: HttpRequest.Builder.() -> Unit): HttpResponse<String> = http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).apply(method).apply {
            cookie?.let { header("Cookie", it) }
            header("Accept-Language", "en")
            header("Sec-Fetch-Dest", if (inFrame) "iframe" else "document")
            header("Sec-Fetch-Site", site)
        }.build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    protected companion object {
        const val ALLOWED = "https://cases.example.org"
        const val RETURN = "https://cases.example.org/zaken/Z-1"
    }
}
