// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.documents.interactive.InteractiveGeneration
import app.epistola.suite.documents.interactive.InteractiveTrigger
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.model.RequestStatus
import app.epistola.suite.documents.queries.GetGenerationJob
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.default
import app.epistola.suite.testing.publishAndRelease
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.time.EpistolaClock
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRef
import com.microsoft.playwright.Route
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Clock
import java.util.UUID

/**
 * The interactive generation form in a browser (contract ADR 0011): the link opens the form with the
 * fields its data contract asks for, named in words and pre-filled; filling one in, previewing and
 * submitting work under the strict CSP, and the person lands on the page saying the document is on
 * its way. A field left empty is marked only once the person tries to go on.
 */
class InteractiveFormUiTest : BasePlaywrightTest() {

    private val objectMapper = ObjectMapper()

    private fun json(text: String): ObjectNode = objectMapper.readValue(text, ObjectNode::class.java)

    @Test
    fun `a person completes the data, previews it and submits`() {
        val request = waitingRequest()

        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))

        assertThat(page.getByTestId("form-title")).hasText("Letter, case Z-1")
        assertThat(page.locator("label[for=field-name]")).containsText("Name")
        assertThat(page.locator("#field-name")).hasValue("Jane")
        assertThat(page.locator("[data-form-progress]")).hasText("1 required field left")
        page.locator("#field-motivation").fill("Because.")
        page.locator("#field-motivation").blur()
        assertThat(page.locator("[data-form-progress]")).hasText("Everything required is filled in.")

        // Wide screens render the preview by itself once nothing required is missing.
        assertThat(page.locator("[data-form-preview-frame]")).isVisible()

        page.getByTestId("form-submit").click()
        assertThat(page.getByTestId("form-closed")).hasAttribute("data-outcome", "SUBMITTED")
    }

    @Test
    fun `submitting sends the browser on to the caller's return address, which the page's policy allows`() {
        // Another origin than this test server's: Chrome holds the redirect after a form post to the
        // page's form-action, so the return address's origin must be in it.
        val request = waitingRequest(returnUrl = "https://suite.test/back")

        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))
        page.locator("#field-motivation").fill("Because.")

        val returned = page.waitForRequest({ it.isNavigationRequest && it.url().startsWith("https://suite.test/back") }) {
            page.getByTestId("form-submit").click()
        }
        org.assertj.core.api.Assertions.assertThat(returned.url()).contains("epistolaRequestStatus=pending")
    }

    @Test
    fun `before the data is complete the preview shows by itself and says it marks what is missing, also on request`() {
        val request = waitingRequest()

        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))
        val message = page.locator("[data-form-preview-message]")
        assertThat(message).hasText("The preview marks what is still missing.")
        assertThat(page.locator("[data-form-preview-frame]")).isVisible()

        page.getByTestId("form-preview-refresh").click()
        assertThat(message).hasText("The preview marks what is still missing.")
        // The preview says what is missing; the fields wait until the person has been there or submits.
        assertThat(page.locator("#field-motivation-error")).hasCount(0)

        page.locator("#field-motivation").fill("Because.")
        assertThat(message).hasText("")
        assertThat(page.locator("[data-form-preview-frame]")).isVisible()
    }

    @Test
    fun `a wrong value has to be corrected before there is a preview`() {
        val request = waitingRequest()

        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))
        page.locator("#field-email").fill("nobody")

        assertThat(page.locator("[data-form-preview-message]")).hasText("Correct the marked fields to see a preview.")
        assertThat(page.locator("[data-form-preview-frame]")).isHidden()
        assertThat(page.locator("#field-email-error")).isVisible()
        assertThat(page.locator("#field-motivation-error")).hasCount(0)

        page.locator("#field-motivation").fill("Because.")
        assertThat(page.locator("[data-form-progress]")).hasText("Correct the marked fields to continue.")
        submitStaysHere(request)

        // Now something is missing that no field shows by itself: a rule across two of them.
        page.locator("#field-email").fill("ada@example.org")
        assertThat(page.locator("[data-form-progress]")).hasText("Something is still missing. The preview marks where.")
        assertThat(page.locator("#field-email-error")).hasCount(0)
        submitStaysHere(request)
        assertThat(page.locator("#field-vat-error")).isVisible()

        page.locator("#field-vat").fill("NL1")
        assertThat(page.locator("[data-form-progress]")).hasText("Everything required is filled in.")
        assertThat(page.locator("[data-form-preview-message]")).hasText("")
        page.getByTestId("form-submit").click()
        assertThat(page.getByTestId("form-closed")).hasAttribute("data-outcome", "SUBMITTED")
    }

    @Test
    fun `data no document can be made from cannot be submitted, until it is changed`() {
        val request = waitingRequest()

        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))
        page.locator("#field-motivation").fill("too wide")
        assertThat(page.locator("[data-form-preview-message]")).containsText("No document can be made from these details.")
        assertThat(page.locator("[data-form-preview-frame]")).isHidden()
        assertThat(page.locator("[data-form-progress]")).containsText("No document can be made from these details.")
        submitStaysHere(request)

        page.locator("#field-motivation").fill("Because.")
        assertThat(page.locator("[data-form-preview-frame]")).isVisible()
        page.getByTestId("form-submit").click()
        assertThat(page.getByTestId("form-closed")).hasAttribute("data-outcome", "SUBMITTED")
    }

    @Test
    fun `more text than the form takes back is said to be too much, and can be shortened`() {
        val request = waitingRequest()

        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))
        // Over the default `max-data-size`, 1 MB.
        page.locator("#field-motivation").fill("a".repeat(1_100_000))
        assertThat(page.locator("[data-form-preview-message]")).hasText("There is more text here than this form can take. Shorten it to continue.")
        submitStaysHere(request)

        page.locator("#field-motivation").fill("Because.")
        assertThat(page.locator("[data-form-preview-message]")).hasText("")
        page.getByTestId("form-submit").click()
        assertThat(page.getByTestId("form-closed")).hasAttribute("data-outcome", "SUBMITTED")
    }

    @Test
    fun `text far over what the form takes back stays in the form, also without a preview`() {
        val request = waitingRequest()
        // Narrow: nothing previews by itself, so nothing has said yet that it is too much.
        page.setViewportSize(400, 800)
        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))
        // More than the web server reads of a form at all.
        page.locator("#field-motivation").fill("a".repeat(3_000_000))

        submitStaysHere(request)
        assertThat(page.locator("[data-form-progress]")).hasText("There is more text here than this form can take. Shorten it to continue.")

        page.locator("#field-motivation").fill("Because.")
        page.getByTestId("form-submit").click()
        assertThat(page.getByTestId("form-closed")).hasAttribute("data-outcome", "SUBMITTED")
    }

    @Test
    fun `a preview the server fails to answer does not keep valid data from being submitted`() {
        val request = waitingRequest()
        page.route("**/preview") { it.fulfill(Route.FulfillOptions().setStatus(502)) }

        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))
        page.locator("#field-motivation").fill("Because.")
        assertThat(page.locator("[data-form-preview-message]")).hasText("The preview could not be loaded. Use Refresh to try again.")
        assertThat(page.locator("[data-form-progress]")).hasText("Everything required is filled in.")

        page.getByTestId("form-submit").click()
        assertThat(page.getByTestId("form-closed")).hasAttribute("data-outcome", "SUBMITTED")
    }

    @Test
    fun `a preview over the limit follows by itself, an answer about older data marks nothing, and Back leaves the form`() {
        val request = waitingRequest()
        var calls = 0
        page.route("**/preview") {
            calls++
            when {
                calls == 1 -> it.fulfill(Route.FulfillOptions().setStatus(429).setHeaders(mapOf("Retry-After" to "1")))

                // A wrong value, corrected while its answer is on the way.
                it.request().postData().orEmpty().contains("nobody") -> {
                    page.locator("#field-email").fill("")
                    it.resume()
                }

                else -> it.resume()
            }
        }

        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))
        val message = page.locator("[data-form-preview-message]")
        assertThat(message).hasText("The preview marks what is still missing.")
        val steps = page.evaluate("history.length")

        page.locator("#field-email").fill("nobody")
        assertThat(page.locator("#field-email")).hasValue("")
        assertThat(message).hasText("The preview marks what is still missing.")
        assertThat(page.locator("#field-email-error")).hasCount(0)
        page.locator("#field-motivation").fill("Because.")
        assertThat(message).hasText("")
        org.assertj.core.api.Assertions.assertThat(page.evaluate("history.length")).isEqualTo(steps)
    }

    /** Submitting sends nothing: no request leaves the page, and the job still waits. */
    private fun submitStaysHere(request: DocumentGenerationRequest) {
        val sent = mutableListOf<String>()
        page.onRequest { if (it.url().endsWith("/submit")) sent += it.url() }
        page.getByTestId("form-submit").click()
        assertThat(page.getByTestId("form-title")).isVisible()
        org.assertj.core.api.Assertions.assertThat(sent).isEmpty()
        org.assertj.core.api.Assertions.assertThat(withMediator { GetGenerationJob(request.tenantKey, request.id).query() }!!.request.status).isEqualTo(RequestStatus.AWAITING_INPUT)
    }

    @Test
    fun `submitting with a required field empty marks it, without leaving the page`() {
        val request = waitingRequest()

        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))
        page.getByTestId("form-submit").click()

        assertThat(page.locator("#field-motivation-error")).hasText("Fill this in.")
        assertThat(page.locator("#field-motivation")).isFocused()
        assertThat(page.getByTestId("form-closed")).hasCount(0)
    }

    /** Prints `motivation`; "too wide" makes its expression cost more than one may, which fails a render. */
    private fun letter(): TemplateDocument {
        val expression = mapOf("type" to "expression", "attrs" to mapOf("expression" to "motivation = 'too wide' ? \$pad(motivation, 900000000) : motivation"))
        val content = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Motivation: "), expression))))
        return TemplateDocument(
            root = "root",
            nodes = mapOf("root" to Node(id = "root", type = "root", slots = listOf("s")), "text" to Node(id = "text", type = "text", props = mapOf("content" to content))),
            slots = mapOf("s" to Slot(id = "s", nodeId = "root", name = "children", children = listOf("text"))),
            themeRef = ThemeRef.Inherit,
        )
    }

    /** A request waiting for input on a released template whose contract requires `name` and `motivation`. */
    private fun waitingRequest(returnUrl: String? = null): DocumentGenerationRequest = withMediator {
        val tenant = TenantKey.of("interactiveformuitest-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenant, "Form UI Tenant")
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), CatalogId.default(TenantId(tenant))))
        CreateDocumentTemplate(variant.templateId, "Letter", catalogVersion = null).execute()
        UpdateDataContract(
            templateId = variant.templateId,
            dataModel = json("""{"type": "object", "properties": {"name": {"type": "string"}, "motivation": {"type": "string"}, "email": {"type": "string", "pattern": "@"}, "vat": {"type": "string"}}, "required": ["name", "motivation"], "dependentRequired": {"email": ["vat"]}}"""),
            dataExamples = listOf(DataExample("example-1", "Example 1", json("""{"name": "Ada", "motivation": "An example."}"""))),
            catalogVersion = null,
        ).execute()
        UpdateVariantContent(variant, letter(), catalogVersion = null).execute()
        mediator.publishAndRelease(variant)
        mediator.releaseNext(variant.templateId.catalogId)
        SaveFeatureToggle(tenant, KnownFeatures.INTERACTIVE_GENERATION, true).execute()
        // The server's request threads run on the system clock: the link is issued on it too.
        EpistolaClock.withClock(Clock.systemUTC()) {
            GenerateDocument(
                catalog = testCatalog(tenant, CatalogKey.DEFAULT),
                templateId = variant.templateId.key,
                variantId = variant.key,
                data = json("""{"name": "Jane"}"""),
                filename = "letter.pdf",
                interactive = InteractiveGeneration(InteractiveTrigger.INCOMPLETE, title = "Letter, case Z-1", returnUrl = returnUrl),
            ).execute()
        }
    }
}
