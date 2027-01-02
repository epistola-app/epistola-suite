// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.model.RequestStatus
import app.epistola.suite.documents.queries.GetGenerationJob
import app.epistola.suite.forms.FormsOfAnApplication
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.time.EpistolaClock
import com.microsoft.playwright.FrameLocator
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.time.Clock

/**
 * The form in a frame on a page of another site (#1746), in a browser: the application's page is on
 * `127.0.0.1`, the form in it on `localhost`, which a browser treats as two sites. So the form works
 * only with the cookie it gets in a frame, and the page around it learns how it ended from messages.
 *
 * The application is a server of its own and not a page Playwright fulfils: the browser holds a page
 * from nowhere for one on the internet, which may not show anything on a local address.
 */
class InteractiveFormInFrameUiTest : BasePlaywrightTest() {

    /** What the application's page holds: the form of the test at hand. */
    @Volatile private var casePage = ""
    private val application: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/cases/Z-1") { exchange ->
            val body = casePage.toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }
    private val applicationOrigin get() = "http://127.0.0.1:${application.address.port}"

    @AfterAll
    fun stopApplication() = application.stop(0)

    @Test
    fun `a person completes the form inside the application's page, which hears that it opened and was submitted`() {
        val request = ask()
        val form = show(request)

        assertThat(form.getByTestId("form-title")).hasText("Letter, case Z-1")
        page.waitForFunction("window.messages.length === 1")
        form.locator("#field-motivation").fill("Because.")
        form.locator("#field-motivation").blur()
        assertThat(form.locator("[data-form-preview-frame]")).isVisible()
        form.getByTestId("form-submit").click()

        assertThat(form.getByTestId("form-closed")).hasAttribute("data-outcome", "SUBMITTED")
        page.waitForFunction("window.messages.length === 2")
        Assertions.assertThat(page.evaluate("window.messages")).isEqualTo(
            listOf(
                mapOf("origin" to baseUrl(), "source" to "epistola-form", "type" to "opened", "requestId" to "${request.id.value}"),
                mapOf("origin" to baseUrl(), "source" to "epistola-form", "type" to "closed", "outcome" to "submitted", "requestId" to "${request.id.value}"),
            ),
        )
        Assertions.assertThat(page.url()).`as`("the person never left").isEqualTo("$applicationOrigin/cases/Z-1")
        Assertions.assertThat(withMediator { GetGenerationJob(request.tenantKey, request.id).query() }!!.request.status).isNotEqualTo(RequestStatus.AWAITING_INPUT)
    }

    @Test
    fun `cancelling inside the application's page tells it so`() {
        val form = show(ask())

        form.getByTestId("form-cancel").click()

        assertThat(form.getByTestId("form-closed")).hasAttribute("data-outcome", "CANCELLED")
        page.waitForFunction("window.messages.some((m) => m.type === 'closed' && m.outcome === 'cancelled')")
    }

    /** The application's page, with the form of [request] in it; it keeps the messages it gets. */
    private fun show(request: DocumentGenerationRequest): FrameLocator {
        casePage = """
            <!DOCTYPE html><title>Case Z-1</title>
            <script>
              window.messages = [];
              window.addEventListener('message', (e) => window.messages.push({ origin: e.origin, ...e.data }));
            </script>
            <iframe id="form" src="${baseUrl()}${request.interactive!!.url!!.substringAfter("https://suite.test")}" width="1200" height="650"></iframe>
        """.trimIndent()
        gotoAndReady("/forms/none")
        page.evaluate("(url) => { window.location.href = url; }", "$applicationOrigin/cases/Z-1")
        page.waitForURL("$applicationOrigin/cases/Z-1")
        return page.frameLocator("#form")
    }

    private fun ask(): DocumentGenerationRequest {
        val forms = withMediator { FormsOfAnApplication(mediator, createTenant("Form in a frame").id, "$applicationOrigin/cases/Z-1", listOf(applicationOrigin)) }
        // The server's request threads run on the system clock: the link is issued on it too.
        return runAs(forms.caller) { EpistolaClock.withClock(Clock.systemUTC()) { forms.request.execute() } }
    }
}
