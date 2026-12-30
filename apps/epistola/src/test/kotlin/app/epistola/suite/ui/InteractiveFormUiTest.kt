// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextDataType
import app.epistola.catalog.protocol.TextPlaceholder
import app.epistola.catalog.protocol.TextRole
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.documents.interactive.InteractiveGeneration
import app.epistola.suite.documents.interactive.InteractiveTrigger
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.queries.GetGenerationJob
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.default
import app.epistola.suite.testing.publishAndRelease
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.texts.commands.CreateText
import app.epistola.suite.time.EpistolaClock
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.assertj.core.api.Assertions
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
    fun `previewing before the data is complete marks what is missing`() {
        val request = waitingRequest()

        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))
        // Nothing marked yet: the person has not been to the empty field.
        assertThat(page.locator("#field-motivation-error")).hasCount(0)
        page.getByTestId("form-preview-refresh").click()

        assertThat(page.locator("[data-form-preview-message]")).hasText("Fill in the marked fields to see a preview.")
        assertThat(page.locator("[data-form-preview-frame]")).isHidden()
        assertThat(page.locator("#field-motivation-error")).isVisible()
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

    @Test
    fun `a person adds standard texts filled in from the data, fills in a blank by editing one, and submits`() {
        val request = waitingTextRequest()

        gotoAndReady(request.interactive!!.url!!.substringAfter("https://suite.test"))

        // The field offers the catalog's texts, filled in from the data the caller sent.
        val choice = page.getByTestId("rich-text-insert-text")
        assertThat(choice.locator("option")).hasText(arrayOf("Add a standard text…", "Granted", "With a reason · 1 to fill in"))
        choice.selectOption("0")
        val texts = page.getByTestId("standard-text")
        assertThat(texts).hasCount(1)
        assertThat(texts.first()).containsText("Granted to Jane.")

        // A text with a blank is made the person's own, and the blank replaced by their words.
        choice.selectOption("1")
        assertThat(texts.nth(1).locator(".ep-field-chip")).hasText("[Reason]")
        texts.nth(1).getByTestId("standard-text-edit").click()
        assertThat(texts.nth(1)).containsText("edited")
        texts.nth(1).locator(".ep-field-chip").click()
        page.keyboard().type("the floor area was measured again")
        assertThat(texts.nth(1).locator(".ep-field-chip")).hasCount(0)

        page.getByTestId("form-submit").click()
        assertThat(page.getByTestId("form-closed")).hasAttribute("data-outcome", "SUBMITTED")

        // What is stored is the letter filled in: the texts' words, not their names.
        val stored = withMediator { GetGenerationJob(request.tenantKey, request.id).query()!!.request.data }.get("motivation").toString()
        Assertions.assertThat(stored)
            .contains("Granted to ")
            .contains("Jane")
            .contains("the floor area was measured again")
            .doesNotContain("standardText")
    }

    /** A request waiting for input on a released template whose rich-text `motivation` offers the catalog's standard texts. */
    private fun waitingTextRequest(): DocumentGenerationRequest = withMediator {
        val tenant = TenantKey.of("interactiveformuitest-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenant, "Form texts UI Tenant")
        val catalog = CatalogId.default(TenantId(tenant))
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), catalog))
        CreateDataType(DataTypeId(DataTypeKey.of("case"), catalog), "Case", schema = mapOf("type" to "object", "properties" to mapOf("name" to mapOf("type" to "string", "title" to "Name"))), catalogVersion = null).execute()
        fun paragraph(vararg content: Map<String, Any?>) = mapOf("type" to "paragraph", "content" to content.toList())
        fun words(text: String) = mapOf("type" to "text", "text" to text)
        fun field(vararg attrs: Pair<String, String>) = mapOf("type" to "field", "attrs" to mapOf(*attrs))
        CreateText(
            TextId(TextKey.of("granted"), catalog),
            "Granted",
            roles = mapOf("case" to TextRole("The case", TextDataType("epistola:dataType/case"))),
            placeholders = listOf(TextPlaceholder(id = "name", label = "Name", expression = "name", role = "case")),
            alternatives = listOf(TextAlternative(mapOf("system.locale" to "en"), mapOf("type" to "doc", "content" to listOf(paragraph(words("Granted to "), field("id" to "name"), words(".")))))),
            catalogVersion = null,
        ).execute()
        CreateText(
            TextId(TextKey.of("reasoned"), catalog),
            "With a reason",
            placeholders = listOf(TextPlaceholder(id = "reason", label = "Reason")),
            alternatives = listOf(TextAlternative(mapOf("system.locale" to "en"), mapOf("type" to "doc", "content" to listOf(paragraph(words("We decided so because "), field("id" to "reason"), words(".")))))),
            catalogVersion = null,
        ).execute()
        CreateDocumentTemplate(variant.templateId, "Letter", catalogVersion = null).execute()
        UpdateDataContract(
            templateId = variant.templateId,
            dataModel = json(
                """{"type": "object", "properties": {"case": {"${'$'}ref": "epistola:dataType/case"},
                   "motivation": {"${'$'}ref": "https://epistola.app/schemas/richtext-block-v2.json", "x-epistola-texts": {"sources": [{}], "roles": {"case": "case"}}}},
                   "required": ["case", "motivation"]}""",
            ),
            dataExamples = listOf(DataExample("example-1", "Example 1", json("""{"case": {"name": "Ada"}, "motivation": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text", "text": "An example."}]}]}}"""))),
            catalogVersion = null,
        ).execute()
        UpdateVariantContent(variant, TestTemplateBuilder.buildMinimal(name = "Letter"), catalogVersion = null).execute()
        mediator.publishAndRelease(variant)
        mediator.releaseNext(catalog)
        SaveFeatureToggle(tenant, KnownFeatures.INTERACTIVE_GENERATION, true).execute()
        SaveFeatureToggle(tenant, KnownFeatures.STANDARD_TEXTS, true).execute()
        EpistolaClock.withClock(Clock.systemUTC()) {
            GenerateDocument(
                catalog = testCatalog(tenant, CatalogKey.DEFAULT),
                templateId = variant.templateId.key,
                variantId = variant.key,
                data = json("""{"case": {"name": "Jane"}}"""),
                filename = "letter.pdf",
                interactive = InteractiveGeneration(InteractiveTrigger.INCOMPLETE, title = "Letter, case Z-2"),
            ).execute()
        }
    }

    /** A request waiting for input on a released template whose contract requires `name` and `motivation`. */
    private fun waitingRequest(returnUrl: String? = null): DocumentGenerationRequest = withMediator {
        val tenant = TenantKey.of("interactiveformuitest-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenant, "Form UI Tenant")
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), CatalogId.default(TenantId(tenant))))
        CreateDocumentTemplate(variant.templateId, "Letter", catalogVersion = null).execute()
        UpdateDataContract(
            templateId = variant.templateId,
            dataModel = json("""{"type": "object", "properties": {"name": {"type": "string"}, "motivation": {"type": "string"}}, "required": ["name", "motivation"]}"""),
            dataExamples = listOf(DataExample("example-1", "Example 1", json("""{"name": "Ada", "motivation": "An example."}"""))),
            catalogVersion = null,
        ).execute()
        UpdateVariantContent(variant, TestTemplateBuilder.buildMinimal(name = "Letter"), catalogVersion = null).execute()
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
