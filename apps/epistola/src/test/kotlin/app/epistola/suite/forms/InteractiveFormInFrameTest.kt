// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.forms

import app.epistola.suite.BaseIntegrationTest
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

/**
 * The form in a frame on another application's page (#1746), over real HTTP with the headers a browser
 * sends: who may show it, the cookie it then gets, and what it tells the page around it instead of
 * sending the browser back. What a browser makes of that is in `InteractiveFormInFrameUiTest`.
 */
class InteractiveFormInFrameTest : BaseIntegrationTest() {

    @LocalServerPort
    private var port: Int = 0

    private val objectMapper = ObjectMapper()
    private val http: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    @Test
    fun `a page the application allows may show the form, whose cookie is then one a browser sends in a frame`() {
        val request = forms(ALLOWED).ask()

        val opened = get(request.link(), inFrame = true)

        assertThat(opened.statusCode()).isEqualTo(303)
        assertThat(opened.cookie()).contains("SameSite=None", "Secure", "Partitioned", "HttpOnly", "Path=/forms/${request.id.value}")
        assertFramedBy(opened, ALLOWED)

        val page = get(request.path(), opened.session(), inFrame = true)
        assertThat(page.statusCode()).isEqualTo(200)
        assertThat(page.cookie()).`as`("the renewed session").contains("SameSite=None", "Partitioned")
        assertFramedBy(page, ALLOWED)
        assertThat(page.says()).isEqualTo(
            objectMapper.readTree("""{"origins": ["$ALLOWED"], "message": {"source": "epistola-form", "type": "opened", "requestId": "${request.id.value}"}}"""),
        )
    }

    @Test
    fun `the same form as a page of its own keeps its Lax cookie, and tells nobody`() {
        val request = forms(ALLOWED).ask()

        val opened = get(request.link())
        val page = get(request.path(), opened.session())

        for (response in listOf(opened, page)) {
            assertThat(response.cookie()).contains("SameSite=Lax").doesNotContain("Partitioned")
        }
        assertThat(page.body()).doesNotContain("form-embed")
        val back = post("${request.path()}/cancel", opened.session(), "guard" to guardOf(page))
        assertThat(back.headers().firstValue("Location").orElseThrow()).startsWith("$RETURN?").contains("epistolaRequestStatus=cancelled")
    }

    @Test
    fun `no other page may show it, and an address taken off the list stops at once`() {
        val forms = forms()
        val request = forms.ask()

        val opened = get(request.link(), inFrame = true)
        assertThat(opened.cookie()).contains("SameSite=Lax").doesNotContain("Partitioned")
        assertNotFramed(opened)
        assertNotFramed(get(request.path(), opened.session(), inFrame = true))

        withMediator { forms.allow(listOf(ALLOWED, "https://portal.example.org")) }
        assertFramedBy(get(request.path(), opened.session(), inFrame = true), "$ALLOWED https://portal.example.org")

        withMediator { forms.allow(emptyList()) }
        assertNotFramed(get(request.path(), opened.session(), inFrame = true))
    }

    @Test
    fun `submitting in a frame tells the page around it, and does not load the caller's page inside itself`() {
        val request = forms(ALLOWED).ask()
        val session = get(request.link(), inFrame = true).session()
        val guard = guardOf(get(request.path(), session, inFrame = true))

        val submitted = post("${request.path()}/submit", session, "guard" to guard, "data" to """{"name": "Jane", "motivation": "Because."}""", inFrame = true)

        assertThat(submitted.statusCode()).isEqualTo(303)
        assertThat(submitted.headers().firstValue("Location")).hasValue(request.path())
        assertThat(status(request)).isNotEqualTo(RequestStatus.AWAITING_INPUT)
        val ended = get(request.path(), session, inFrame = true)
        assertFramedBy(ended, ALLOWED)
        assertThat(ended.message()).isEqualTo(mapOf("source" to "epistola-form", "type" to "closed", "outcome" to "submitted", "requestId" to "${request.id.value}"))
        assertThat(ended.body()).`as`("the way back, in the whole window").contains("href=\"$RETURN\"", "target=\"_top\"")
    }

    @Test
    fun `cancelling in a frame tells the page around it`() {
        val request = forms(ALLOWED).ask()
        val session = get(request.link(), inFrame = true).session()
        val guard = guardOf(get(request.path(), session, inFrame = true))

        assertThat(post("${request.path()}/cancel", session, "guard" to guard, inFrame = true).headers().firstValue("Location")).hasValue(request.path())
        assertThat(get(request.path(), session, inFrame = true).message()).containsEntry("type", "closed").containsEntry("outcome", "cancelled")
    }

    @Test
    fun `a session that ran out is said in the frame, only to who had the form open`() {
        val request = forms(ALLOWED).ask()
        val guard = guardOf(get(request.path(), get(request.link(), inFrame = true).session(), inFrame = true))

        val late = post("${request.path()}/submit", "epistola_form=ended", "guard" to guard, "data" to "{}", inFrame = true)
        assertThat(late.statusCode()).isEqualTo(404)
        assertFramedBy(late, ALLOWED)
        assertThat(late.message()).containsEntry("type", "closed").containsEntry("outcome", "session-ended")
        assertThat(status(request)).isEqualTo(RequestStatus.AWAITING_INPUT)

        // Without that proof the answer is that of a form that does not exist.
        for (response in listOf(
            post("${request.path()}/submit", "epistola_form=ended", "guard" to "forged", "data" to "{}", inFrame = true),
            get(request.path(), inFrame = true),
            get("${request.path()}?authCode=forged.code", inFrame = true),
        )) {
            assertThat(response.statusCode()).isEqualTo(404)
            assertThat(response.body()).doesNotContain("form-embed")
            assertNotFramed(response)
        }
    }

    @Test
    fun `a post that another site or host makes does nothing, whatever it carries`() {
        val request = forms(ALLOWED).ask()
        val session = get(request.link(), inFrame = true).session()
        val guard = guardOf(get(request.path(), session, inFrame = true))

        for (site in listOf("cross-site", "same-site")) {
            val response = post("${request.path()}/cancel", session, "guard" to guard, inFrame = true, site = site)
            assertThat(response.statusCode()).`as`(site).isEqualTo(404)
        }
        assertThat(status(request)).isEqualTo(RequestStatus.AWAITING_INPUT)

        assertThat(post("${request.path()}/cancel", session, "guard" to guard, inFrame = true, site = "same-origin").statusCode()).isEqualTo(303)
        assertThat(status(request)).isEqualTo(RequestStatus.CANCELLED)
    }

    // ---------------------------------------------------------------------------------------------

    private fun assertFramedBy(response: HttpResponse<String>, origins: String) {
        assertThat(response.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("frame-ancestors $origins;", "script-src 'self'", "form-action 'self'")
        assertThat(response.headers().firstValue("X-Frame-Options")).isEmpty()
    }

    private fun assertNotFramed(response: HttpResponse<String>) {
        assertThat(response.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("frame-ancestors 'none';")
        assertThat(response.headers().firstValue("X-Frame-Options")).hasValue("DENY")
    }

    private fun forms(vararg embedOrigins: String) = withMediator { FormsOfAnApplication(mediator, createTenant("Form in a frame").id, RETURN, embedOrigins.toList()) }

    // The server's request threads run on the system clock: the link is issued on it too.
    private fun FormsOfAnApplication.ask(): DocumentGenerationRequest = runAs(caller) { EpistolaClock.withClock(Clock.systemUTC()) { request.execute() } }

    private fun DocumentGenerationRequest.path() = "/forms/${id.value}"
    private fun DocumentGenerationRequest.link() = interactive!!.url!!.substringAfter("https://suite.test")
    private fun status(request: DocumentGenerationRequest) = withMediator { GetGenerationJob(request.tenantKey, request.id).query()!!.request.status }

    private fun HttpResponse<String>.cookie(): String = headers().firstValue("Set-Cookie").orElseThrow()
    private fun HttpResponse<String>.session(): String = cookie().substringBefore(';')
    private fun HttpResponse<String>.says(): JsonNode = objectMapper.readTree(body().substringAfter("id=\"form-embed\">").substringBefore("</script>"))
    private fun HttpResponse<String>.message(): Map<String, String> = says().get("message").properties().associate { it.key to it.value.asString() }
    private fun guardOf(page: HttpResponse<String>): String = Regex("""name="guard" value="([^"]+)"""").find(page.body())!!.groupValues[1]

    private fun get(path: String, cookie: String? = null, inFrame: Boolean = false): HttpResponse<String> = send(path, cookie, inFrame, if (inFrame) "cross-site" else "none") { GET() }

    private fun post(path: String, cookie: String, vararg fields: Pair<String, String>, inFrame: Boolean = false, site: String = "same-origin"): HttpResponse<String> = send(path, cookie, inFrame, site) {
        header("Content-Type", "application/x-www-form-urlencoded")
        POST(HttpRequest.BodyPublishers.ofString(fields.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }))
    }

    private fun send(path: String, cookie: String?, inFrame: Boolean, site: String, method: HttpRequest.Builder.() -> Unit): HttpResponse<String> = http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).apply(method).apply {
            cookie?.let { header("Cookie", it) }
            header("Sec-Fetch-Dest", if (inFrame) "iframe" else "document")
            header("Sec-Fetch-Site", site)
        }.build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    private companion object {
        const val ALLOWED = "https://cases.example.org"
        const val RETURN = "https://cases.example.org/zaken/Z-1"
    }
}
