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

/**
 * The form in a frame on another application's page (#1746), over real HTTP with the headers a browser
 * sends: who may show it, the cookie it then gets, and what it tells the page around it instead of
 * sending the browser back. What a browser makes of that is in `InteractiveFormInFrameUiTest`.
 */
class InteractiveFormInFrameTest : FormInFrameTestBase() {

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
    fun `the page around the form may load again, whose link is then used, while the person's session lasts`() {
        val request = forms(ALLOWED).ask()
        val link = request.link()
        val session = get(link, inFrame = true).session()

        val again = get(link, session, inFrame = true)

        assertThat(again.statusCode()).isEqualTo(303)
        assertThat(again.headers().firstValue("Location")).hasValue(request.path())
        assertThat(get(request.path(), session, inFrame = true).message()).containsEntry("type", "opened")
        for (other in listOf(null, "epistola_form=ended", get(forms(ALLOWED).ask().link(), inFrame = true).session())) {
            val refused = get(link, other, inFrame = true)
            assertThat(refused.statusCode()).`as`("a used link opens nothing for anybody else").isEqualTo(404)
            assertNotFramed(refused)
        }
    }

    @Test
    fun `a form that ended while it was open is said to have ended, not that a fresh link opens it`() {
        val forms = forms(ALLOWED)
        val request = forms.ask()
        val guard = guardOf(get(request.path(), get(request.link(), inFrame = true).session(), inFrame = true))
        runAs(forms.caller) { CancelGenerationJob(request.tenantKey, request.id).execute() }

        val late = post("${request.path()}/submit", "epistola_form=ended", "guard" to guard, "data" to "{}", inFrame = true)

        assertFramedBy(late, ALLOWED)
        assertThat(late.message()).containsEntry("type", "closed").containsEntry("outcome", "cancelled")
        assertThat(post("${request.path()}/submit", "epistola_form=ended", "guard" to "forged", "data" to "{}", inFrame = true).body()).doesNotContain("form-embed")
    }

    @Test
    fun `a failure while submitting is said in the frame, where the error page could not be shown`() {
        val request = forms(ALLOWED).ask(locale = "nl-NL")
        val session = get(request.link(), inFrame = true).session()
        val guard = guardOf(get(request.path(), session, inFrame = true))

        // Valid for the contract, and a character the database refuses to store.
        val failed = post("${request.path()}/submit", session, "guard" to guard, "data" to "{\"name\": \"Jane\", \"motivation\": \"a\\u0000b\"}", inFrame = true)

        assertThat(failed.statusCode()).isEqualTo(400)
        assertFramedBy(failed, ALLOWED)
        assertThat(failed.body()).contains("data-testid=\"form-failed\"", "href=\"${request.path()}\"", "lang=\"nl\"", "Opnieuw proberen", "een teken dat niet kan worden opgeslagen")
        assertThat(get(request.path(), session, inFrame = true).message()).`as`("trying again").containsEntry("type", "opened")
    }

    @Test
    fun `a form with too much text is shown again in the frame, and the page around it hears that it is open`() {
        val request = forms(ALLOWED).ask()
        val session = get(request.link(), inFrame = true).session()
        val guard = guardOf(get(request.path(), session, inFrame = true))

        val refused = post("${request.path()}/submit", session, "guard" to guard, "data" to "{\"name\": \"Jane\", \"motivation\": \"${"a".repeat(1_100_000)}\"}", inFrame = true)

        assertThat(refused.statusCode()).isEqualTo(413)
        assertFramedBy(refused, ALLOWED)
        assertThat(refused.message()).containsEntry("type", "opened")
        assertThat(status(request)).isEqualTo(RequestStatus.AWAITING_INPUT)
    }

    @Test
    fun `the closing page speaks the form's language, not the browser's`() {
        val request = forms(ALLOWED).ask(locale = "nl-NL")
        val session = get(request.link(), inFrame = true).session()
        post("${request.path()}/cancel", session, "guard" to guardOf(get(request.path(), session, inFrame = true)), inFrame = true)

        assertThat(get(request.path(), session, inFrame = true).body()).contains("lang=\"nl\"", "Geannuleerd").doesNotContain("Cancelled")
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
}
