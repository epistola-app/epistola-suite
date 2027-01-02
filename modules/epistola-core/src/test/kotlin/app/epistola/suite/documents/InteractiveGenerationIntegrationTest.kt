// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents

import app.epistola.suite.applications.commands.CreateApplication
import app.epistola.suite.applications.commands.SetApplicationReturnUrls
import app.epistola.suite.applications.queries.GetApplication
import app.epistola.suite.catalog.releases.GetCatalogDraft
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.EnvironmentId
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.documents.commands.CancelFormOutcome
import app.epistola.suite.documents.commands.CancelGenerationJob
import app.epistola.suite.documents.commands.CancelInteractiveForm
import app.epistola.suite.documents.commands.ExpireInteractiveForms
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.documents.commands.RedeemFormLink
import app.epistola.suite.documents.commands.SubmitFormOutcome
import app.epistola.suite.documents.commands.SubmitInteractiveForm
import app.epistola.suite.documents.interactive.FormDefinition
import app.epistola.suite.documents.interactive.FormOutcome
import app.epistola.suite.documents.interactive.FormSession
import app.epistola.suite.documents.interactive.InteractiveFormLinks
import app.epistola.suite.documents.interactive.InteractiveFormPreview
import app.epistola.suite.documents.interactive.InteractiveGeneration
import app.epistola.suite.documents.interactive.InteractiveLink
import app.epistola.suite.documents.interactive.InteractiveTrigger
import app.epistola.suite.documents.model.CancelReason
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.model.RequestStatus
import app.epistola.suite.documents.queries.FormPreviewOutcome
import app.epistola.suite.documents.queries.GetEndedForm
import app.epistola.suite.documents.queries.GetGenerationJob
import app.epistola.suite.documents.queries.GetInteractiveForm
import app.epistola.suite.documents.queries.GetInteractiveFormSize
import app.epistola.suite.documents.queries.InteractiveFormSize
import app.epistola.suite.documents.queries.InteractiveFormView
import app.epistola.suite.documents.queries.ListGenerationJobs
import app.epistola.suite.documents.queries.PreviewInteractiveForm
import app.epistola.suite.environments.commands.CreateEnvironment
import app.epistola.suite.environments.commands.DeployCatalogRelease
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.generation.DraftDocumentRenderer
import app.epistola.suite.generation.generationContext
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.EpistolaPrincipal
import app.epistola.suite.security.PrincipalApplication
import app.epistola.suite.security.TenantRole
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.tenants.commands.DeleteTenant
import app.epistola.suite.testing.DocumentSetup
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.ThenScope
import app.epistola.suite.testing.default
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRef
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayInputStream
import java.time.Duration
import java.time.ZoneOffset
import java.util.UUID

/**
 * Interactive generation (contract ADR 0011) at acceptance: whether a request waits for input, what
 * its form asks for, the limits on its link, and cancelling it.
 */
@Timeout(60)
class InteractiveGenerationIntegrationTest : IntegrationTestBase() {

    @Autowired
    private lateinit var jdbi: Jdbi

    @Autowired
    private lateinit var draftRenderer: DraftDocumentRenderer

    @Autowired
    private lateinit var formLinks: InteractiveFormLinks

    private val objectMapper = ObjectMapper()

    private fun json(text: String): ObjectNode = objectMapper.readValue(text, ObjectNode::class.java)

    private val contract = """
        {
          "type": "object",
          "properties": {
            "customer": {
              "type": "object",
              "properties": { "name": { "type": "string" }, "phone": { "type": "string" } },
              "required": ["name"]
            },
            "invoiceDate": { "type": "string", "format": "date" },
            "remark": { "${"$"}ref": "https://epistola.app/schemas/richtext-block-v2.json" }
          },
          "required": ["customer", "invoiceDate"]
        }
    """

    private val complete = """{"customer": {"name": "Ada"}, "invoiceDate": "2026-11-19"}"""

    /** Prints `customer.name`, so the analysis knows the template reads it. */
    private fun templateReadingName(): TemplateDocument = templatePrinting("customer.name")

    private fun templatePrinting(expression: String): TemplateDocument {
        val text = Node(
            id = "text",
            type = "text",
            props = mapOf(
                "content" to mapOf(
                    "type" to "doc",
                    "content" to listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(mapOf("type" to "expression", "attrs" to mapOf("expression" to expression))),
                        ),
                    ),
                ),
            ),
        )
        return TemplateDocument(
            root = "root",
            nodes = mapOf("root" to Node(id = "root", type = "root", slots = listOf("root-slot")), "text" to text),
            slots = mapOf("root-slot" to Slot(id = "root-slot", nodeId = "root", name = "children", children = listOf("text"))),
            themeRef = ThemeRef.Inherit,
        )
    }

    private fun withReleasedTemplate(featureOn: Boolean = true, model: TemplateDocument = templateReadingName(), block: ThenScope.(DocumentSetup) -> Unit) = scenario {
        given {
            val tenant = tenant("Interactive Tenant")
            val template = template(tenant.id, "Invoice")
            val templateId = TemplateId(template.id, CatalogId.default(TenantId(tenant.id)))
            val variant = variant(templateId, "Default")
            val variantId = VariantId(variant.id, templateId)
            UpdateDataContract(
                templateId = templateId,
                dataModel = json(contract),
                // An example that would satisfy the contract: a job must never fall back to it.
                dataExamples = listOf(DataExample("example-1", "Example 1", json(complete))),
                catalogVersion = null,
            ).let(::execute)
            val published = released(variantId, model)
            if (featureOn) execute(SaveFeatureToggle(tenant.id, KnownFeatures.INTERACTIVE_GENERATION, true))
            DocumentSetup(tenant, template, variant, published)
        }.whenever { it }.then { setup, _ -> block(setup) }
    }

    private fun DocumentSetup.generate(data: String, interactive: InteractiveGeneration?) = GenerateDocument(
        catalog = testCatalog(tenant.id, CatalogKey.DEFAULT),
        templateId = template.id,
        variantId = variant.id,
        data = json(data),
        filename = "invoice.pdf",
        interactive = interactive,
    )

    private val incomplete = InteractiveGeneration(trigger = InteractiveTrigger.INCOMPLETE)

    @Test
    fun `without the feature, incomplete with complete data renders from the caller's data and nothing is echoed`() = withReleasedTemplate(featureOn = false) { setup ->
        val request = execute(setup.generate(complete, incomplete))

        assertThat(request.status).isEqualTo(RequestStatus.PENDING)
        assertThat(request.interactive).isNull()
    }

    @Test
    fun `without the feature, incomplete with missing data is refused, since a person would have to complete it`() = withReleasedTemplate(featureOn = false) { setup ->
        val error = assertThrows<ValidationException> { execute(setup.generate("""{"customer": {}}""", incomplete)) }

        assertThat(error.field).isEqualTo("interactive.trigger")
        assertThat(error.code).isEqualTo(ValidationCode.INTERACTIVE_GENERATION_UNAVAILABLE)
        assertThat(storedRequests(setup)).`as`("refused before anything is stored").isZero()
    }

    @Test
    fun `always without the feature is refused, since the caller asked that a person complete the data`() = withReleasedTemplate(featureOn = false) { setup ->
        val error = assertThrows<ValidationException> {
            execute(setup.generate(complete, InteractiveGeneration(trigger = InteractiveTrigger.ALWAYS)))
        }

        assertThat(error.field).isEqualTo("interactive.trigger")
        assertThat(error.code).isEqualTo(ValidationCode.INTERACTIVE_GENERATION_UNAVAILABLE)
        // Refused before anything is stored: the caller gets no job to render the unchecked data.
        assertThat(storedRequests(setup)).isZero()
    }

    private fun storedRequests(setup: DocumentSetup): Int = jdbi.withHandle<Int, Exception> { handle ->
        handle.createQuery("SELECT count(*) FROM document_generation_requests WHERE tenant_key = :t").bind("t", setup.tenant.id.value).mapTo(Int::class.java).one()
    }

    @Test
    fun `incomplete with complete data renders at once, and still echoes the form`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate(complete, incomplete))

        assertThat(request.status).isEqualTo(RequestStatus.PENDING)
        val interactive = requireNotNull(request.interactive)
        assertThat(interactive.trigger).isEqualTo(InteractiveTrigger.INCOMPLETE)
        assertThat(interactive.url).isNull()
        assertThat(interactive.expiresAt).isNull()
        assertThat(interactive.missingFields).isEmpty()
        assertThat(interactive.editedFields).isEmpty()
        assertThat(stored(request)).`as`("complete data: nothing asked").isEqualTo(Stored(callerDataIncomplete = false, asked = false))
    }

    @Test
    fun `incomplete with missing data waits for input and asks for what is missing`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("""{"customer": {}}""", incomplete))

        assertThat(request.status).isEqualTo(RequestStatus.AWAITING_INPUT)
        val interactive = requireNotNull(request.interactive)
        assertThat(interactive.url).startsWith("https://suite.test/forms/${request.id.value}?authCode=")
        assertThat(interactive.expiresAt).isNotNull()
        // A link opens for minutes (link-lifetime, 15 by default); the request waits a day.
        assertThat(interactive.urlExpiresAt).isEqualTo(testClock.instant().plus(Duration.ofMinutes(15)).atOffset(ZoneOffset.UTC))
        assertThat(interactive.missingFields.map { it.path to it.required }).contains("/customer/name" to true, "/invoiceDate" to true)
        assertThat(interactive.editedFields).isNull()
        assertThat(stored(request)).isEqualTo(Stored(callerDataIncomplete = true, asked = true))
    }

    @Test
    fun `incomplete with an invalid value waits for input`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("""{"customer": {"name": "Ada"}, "invoiceDate": 42}""", incomplete))

        assertThat(request.status).isEqualTo(RequestStatus.AWAITING_INPUT)
        assertThat(stored(request)).`as`("an invalid value is incomplete data").isEqualTo(Stored(callerDataIncomplete = true, asked = true))
    }

    @Test
    fun `empty data is an empty form, never a data example`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", incomplete))

        assertThat(request.status).isEqualTo(RequestStatus.AWAITING_INPUT)
        assertThat(request.interactive!!.missingFields.map { it.path }).contains("/customer", "/invoiceDate")
    }

    @Test
    fun `always waits for input even when the data is complete`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate(complete, InteractiveGeneration(trigger = InteractiveTrigger.ALWAYS)))

        assertThat(request.status).isEqualTo(RequestStatus.AWAITING_INPUT)
        assertThat(request.interactive!!.url).isNotNull()
        assertThat(stored(request)).`as`("asked although the data was complete").isEqualTo(Stored(callerDataIncomplete = false, asked = true))
    }

    private data class Stored(val callerDataIncomplete: Boolean, val asked: Boolean)

    /** As stored and read back by the job status: the database computes `asked`. */
    private fun ThenScope.stored(request: DocumentGenerationRequest): Stored = requireNotNull(job(request).interactive).let { Stored(it.callerDataIncomplete, it.asked) }

    @Test
    fun `a waiting request is never claimed by a worker`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", incomplete))

        drainGenerationJobs(setup.tenant.id)

        assertThat(job(request).status).isEqualTo(RequestStatus.AWAITING_INPUT)
    }

    @Test
    fun `the job status hands out a fresh link on every call, and a listing none`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", incomplete))

        val first = requireNotNull(job(request).interactive?.url)
        val second = requireNotNull(job(request).interactive?.url)

        assertThat(first).isNotEqualTo(second).isNotEqualTo(request.interactive?.url)
        // Links handed out earlier keep working until their own expiry: neither revokes the other.
        assertThat(redeem(first)).isNotNull()
        assertThat(redeem(second)).isNotNull()
        val listed = query(ListGenerationJobs(setup.tenant.id, status = RequestStatus.AWAITING_INPUT)).single { it.id == request.id }
        assertThat(listed.interactive?.url).isNull()
        assertThat(listed.interactive?.expiresAt).isNotNull()
    }

    @Test
    fun `the job status hands a link only to the caller that asked, never to another reader of the job`() = withReleasedTemplate { setup ->
        val caseSystem = applicationPrincipal(setup.tenant.id, urls = emptyList())
        val request = runAs(caseSystem) { setup.generate("{}", incomplete).execute() }
        fun linkFor(principal: EpistolaPrincipal): String? = runAs(principal) { GetGenerationJob(request.tenantKey, request.id).query() }!!.request.interactive?.url

        assertThat(linkFor(caseSystem)).`as`("the application that asked").isNotNull()
        assertThat(linkFor(caseSystem.copy(userId = UserKey.of(UUID.randomUUID())))).`as`("the same application, through another key").isNotNull()

        val reporting = applicationPrincipal(setup.tenant.id, urls = emptyList(), roles = setOf(TenantRole.DOCUMENT_READER), seesAllDocuments = true)
        val reader = personPrincipal(setup.tenant.id, setOf(TenantRole.DOCUMENT_READER))
        val administrator = personPrincipal(setup.tenant.id, TenantRole.entries.toSet())
        for ((who, principal) in listOf("an application that sees every document" to reporting, "a reader" to reader, "an administrator" to administrator)) {
            val seen = runAs(principal) { GetGenerationJob(request.tenantKey, request.id).query() }
            assertThat(seen).`as`("%s sees the job", who).isNotNull()
            assertThat(seen!!.request.interactive?.expiresAt).`as`("%s sees that it waits", who).isNotNull()
            assertThat(seen.request.interactive?.url).`as`("%s gets no link to its form", who).isNull()
        }
    }

    @Test
    fun `a caller without an application gets links to its own requests only`() = withReleasedTemplate { setup ->
        val person = personPrincipal(setup.tenant.id, TenantRole.entries.toSet())
        val request = runAs(person) { setup.generate("{}", incomplete).execute() }

        assertThat(runAs(person) { GetGenerationJob(request.tenantKey, request.id).query() }!!.request.interactive?.url).isNotNull()
        val colleague = personPrincipal(setup.tenant.id, TenantRole.entries.toSet())
        assertThat(runAs(colleague) { GetGenerationJob(request.tenantKey, request.id).query() }!!.request.interactive?.url).isNull()
    }

    @Test
    fun `deleting what a waiting request belongs to deletes its form too, with the personal data it holds`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("""{"customer": {"name": "Jane"}}""", incomplete))
        assertThat(formRows(request)).isEqualTo(1)

        execute(DeleteTenant(setup.tenant.id))

        assertThat(requestRows(request)).`as`("the request, by the tenant's cascade").isZero()
        assertThat(formRows(request)).`as`("its form, the caller's data and texts").isZero()
    }

    @Test
    fun `an expiry above the installation's maximum is refused`() = withReleasedTemplate { setup ->
        // The default maximum is 7 days.
        val error = assertThrows<ValidationException> {
            execute(setup.generate("{}", InteractiveGeneration(InteractiveTrigger.INCOMPLETE, expiresInMinutes = 7 * 24 * 60 + 1)))
        }

        assertThat(error.field).isEqualTo("interactive.expiresInMinutes")
        assertThat(error.code).isEqualTo(ValidationCode.MAXIMUM)
    }

    @Test
    fun `a return URL on an origin that is not allowed is refused`() = withReleasedTemplate { setup ->
        val error = assertThrows<ValidationException> {
            execute(setup.generate("{}", InteractiveGeneration(InteractiveTrigger.INCOMPLETE, returnUrl = "https://cases.example.org/z/1")))
        }

        assertThat(error.field).isEqualTo("interactive.returnUrl")
        assertThat(error.code).isEqualTo(ValidationCode.URL_NOT_ALLOWED)
    }

    @Test
    fun `a look-alike of the installation's own origin is refused`() = withReleasedTemplate { setup ->
        val error = assertThrows<ValidationException> {
            execute(
                setup.generate(
                    "{}",
                    InteractiveGeneration(InteractiveTrigger.INCOMPLETE, links = listOf(InteractiveLink("Case", "https://suite.test.evil.example/x"))),
                ),
            )
        }

        assertThat(error.field).isEqualTo("interactive.links[0].url")
        assertThat(error.code).isEqualTo(ValidationCode.URL_NOT_ALLOWED)
    }

    @Test
    fun `the installation's own origin is always allowed`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", InteractiveGeneration(InteractiveTrigger.INCOMPLETE, returnUrl = "https://suite.test/tenants/x/generation-history")))

        assertThat(request.status).isEqualTo(RequestStatus.AWAITING_INPUT)
    }

    @Test
    fun `an application is held to its own return addresses, not the installation's`() = withReleasedTemplate { setup ->
        val caseSystem = applicationPrincipal(setup.tenant.id, urls = listOf("https://Cases.Example.org/"))
        val back = InteractiveGeneration(InteractiveTrigger.INCOMPLETE, returnUrl = "https://cases.example.org/zaken/Z-1")

        val accepted = runAs(caseSystem) { setup.generate("{}", back).execute() }
        assertThat(accepted.status).isEqualTo(RequestStatus.AWAITING_INPUT)

        val other = applicationPrincipal(setup.tenant.id, urls = emptyList())
        val error = assertThrows<ValidationException> { runAs(other) { setup.generate("{}", back).execute() } }
        assertThat(error.code).isEqualTo(ValidationCode.URL_NOT_ALLOWED)
    }

    @Test
    fun `an application's return address with a path allows only what lies under that path`() = withReleasedTemplate { setup ->
        val caseSystem = applicationPrincipal(setup.tenant.id, urls = listOf("https://cases.example.org/zaken"))

        val under = InteractiveGeneration(InteractiveTrigger.INCOMPLETE, returnUrl = "https://cases.example.org/zaken/Z-1")
        assertThat(runAs(caseSystem) { setup.generate("{}", under).execute() }.status).isEqualTo(RequestStatus.AWAITING_INPUT)

        listOf("https://cases.example.org/admin", "https://cases.example.org/zakenlijst", "https://cases.example.org/zaken/../admin").forEach { url ->
            val error = assertThrows<ValidationException> { runAs(caseSystem) { setup.generate("{}", InteractiveGeneration(InteractiveTrigger.INCOMPLETE, returnUrl = url)).execute() } }
            assertThat(error.code).describedAs(url).isEqualTo(ValidationCode.URL_NOT_ALLOWED)
        }
    }

    @Test
    fun `an application's return addresses are http addresses without a query, stored normalised`() = withReleasedTemplate { setup ->
        val application = execute(CreateApplication(tenantKey = setup.tenant.id, name = "Cases", roles = TenantRole.entries.toSet())).id

        val error = assertThrows<ValidationException> {
            execute(SetApplicationReturnUrls(setup.tenant.id, application, listOf("https://cases.example.org/zaken", "https://cases.example.org/zaken?tab=1")))
        }
        assertThat(error.field).isEqualTo("urls[1]")

        execute(SetApplicationReturnUrls(setup.tenant.id, application, listOf("https://Cases.Example.org/zaken/", "https://cases.example.org/zaken")))
        assertThat(withMediator { GetApplication(setup.tenant.id, application).query() }!!.allowedReturnUrls).containsExactly("https://cases.example.org/zaken")
    }

    @Test
    fun `cancelling a waiting request records the caller and delivers one cancelled result without data`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("""{"customer": {}}""", incomplete))

        execute(CancelGenerationJob(setup.tenant.id, request.id))

        val cancelled = job(request)
        assertThat(cancelled.status).isEqualTo(RequestStatus.CANCELLED)
        assertThat(cancelled.cancelReason).isEqualTo(CancelReason.CALLER)
        assertThat(cancelled.interactive!!.url).isNull()
        assertThat(results(request)).containsExactly(ResultLine("CANCELLED", "CALLER", hasData = false))
    }

    @Test
    fun `cancelling a request without a form delivers no result, as before`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate(complete, interactive = null))

        execute(CancelGenerationJob(setup.tenant.id, request.id))

        assertThat(job(request).cancelReason).isEqualTo(CancelReason.CALLER)
        assertThat(results(request)).isEmpty()
    }

    // ---------------------------------------------------------------------------------------------
    // The form: looking it up, submitting, cancelling, expiring
    // ---------------------------------------------------------------------------------------------

    /** Opens [url] as the person's browser does: redeems its code into a session on the form. */
    private fun ThenScope.redeem(url: String): FormSession? {
        val requestId = GenerationRequestKey.of(UUID.fromString(url.substringAfter("/forms/").substringBefore('?')))
        return execute(RedeemFormLink(requestId, url.substringAfter("authCode=")))
    }

    /** A session on [request]'s form, from the link it was accepted with. */
    private fun ThenScope.sessionOn(request: DocumentGenerationRequest): String = requireNotNull(redeem(requireNotNull(request.interactive?.url))).token

    @Test
    fun `the link opens the form with the bound contract, the caller's data and texts`() = withReleasedTemplate { setup ->
        val request = execute(
            setup.generate(
                """{"customer": {"phone": "555"}}""",
                InteractiveGeneration(InteractiveTrigger.INCOMPLETE, title = "Invoice, case Z-1", instructions = "Fill in the date.\nCheck the name."),
            ),
        )

        val form = query(GetInteractiveForm(request.id, sessionOn(request)))

        assertThat(form).isInstanceOf(InteractiveFormView.Open::class.java)
        form as InteractiveFormView.Open
        assertThat(form.requestId).isEqualTo(request.id)
        assertThat(form.title).isEqualTo("Invoice, case Z-1")
        assertThat(form.instructions).isEqualTo("Fill in the date.\nCheck the name.")
        assertThat(form.data).isEqualTo(json("""{"customer": {"phone": "555"}}"""))
        assertThat((form.definition as FormDefinition.Generated).schema!!.get("required").values().map { it.asString() }).containsExactly("customer", "invoiceDate")
        assertThat(form.analysis.valid).isFalse()
    }

    @Test
    fun `a link opens the form once`() = withReleasedTemplate { setup ->
        val url = requireNotNull(execute(setup.generate("{}", incomplete)).interactive?.url)

        assertThat(redeem(url)).isNotNull()
        assertThat(redeem(url)).`as`("a replayed code").isNull()
    }

    @Test
    fun `a forged code, another request's code or an expired one opens nothing`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", incomplete))
        val other = execute(setup.generate("{}", incomplete))
        val url = requireNotNull(request.interactive?.url)
        val code = url.substringAfter("authCode=")

        assertThat(execute(RedeemFormLink(request.id, code.dropLast(2) + "AA"))).`as`("a tampered signature").isNull()
        assertThat(execute(RedeemFormLink(other.id, code))).`as`("another request's code").isNull()
        assertThat(execute(RedeemFormLink(request.id, "not-a-code"))).isNull()

        testClock.advanceBy(Duration.ofMinutes(16))
        assertThat(redeem(url)).`as`("a code past its 15 minutes").isNull()
        assertThat(redeem(requireNotNull(job(request).interactive?.url))).`as`("a fresh link still opens it").isNotNull()
    }

    @Test
    fun `a session works only on its own form`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", incomplete))
        val other = execute(setup.generate("{}", incomplete))
        val session = sessionOn(request)

        assertThat(query(GetInteractiveForm(other.id, session))).isNull()
        assertThat(execute(SubmitInteractiveForm(other.id, session, json(complete)))).isNull()
        assertThat(execute(CancelInteractiveForm(other.id, session))).isNull()
        assertThat(query(GetInteractiveForm(request.id, "forged.session"))).isNull()
    }

    @Test
    fun `the size of the caller's data is known to a session on the form, also once it is closed`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("""{"customer": {"name": "Zoë"}}""", incomplete))
        val session = sessionOn(request)
        val bytes = """{"customer":{"name":"Zoë"}}""".toByteArray().size

        assertThat(query(GetInteractiveFormSize(request.id, session))).isEqualTo(InteractiveFormSize(bytes, open = true))
        assertThat(query(GetInteractiveFormSize(request.id, "forged.session"))).isNull()

        execute(CancelInteractiveForm(request.id, session))
        assertThat(query(GetInteractiveFormSize(request.id, session))).isEqualTo(InteractiveFormSize(bytes, open = false))
    }

    @Test
    fun `a session outlives its link while the person keeps working, and ends after an idle hour`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", incomplete))
        val session = sessionOn(request)

        testClock.advanceBy(Duration.ofMinutes(50))
        val renewed = query(GetInteractiveForm(request.id, session)) as InteractiveFormView.Open

        testClock.advanceBy(Duration.ofMinutes(50))
        assertThat(query(GetInteractiveForm(request.id, session))).`as`("the first session, 100 idle minutes old").isNull()
        assertThat(query(GetInteractiveForm(request.id, renewed.session.token))).isInstanceOf(InteractiveFormView.Open::class.java)
    }

    @Test
    fun `who had the form open learns how it ended after their session, and nothing while it is open`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", incomplete.copy(locale = "nl-NL", expiresInMinutes = 90)))
        val guard = formLinks.formGuard(request.id)
        testClock.advanceBy(Duration.ofMinutes(61))
        assertThat(query(GetEndedForm(request.id, guard))).`as`("the session is over, the form is not").isNull()

        testClock.advanceBy(Duration.ofMinutes(30))

        val ended = query(GetEndedForm(request.id, guard))
        assertThat(ended?.outcome).isEqualTo(FormOutcome.EXPIRED)
        assertThat(ended?.pageLocale).isEqualTo("nl-NL")
        assertThat(query(GetEndedForm(request.id, "forged"))).isNull()
    }

    @Test
    fun `a preview renders the bound template, marking what is missing, never a wrong value or another form`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("""{"customer": {}}""", incomplete))
        val other = execute(setup.generate("{}", incomplete))
        val session = sessionOn(request)

        val rendered = query(PreviewInteractiveForm(request.id, session, json(complete)))
        assertThat(rendered).isInstanceOf(FormPreviewOutcome.Rendered::class.java)
        assertThat((rendered as FormPreviewOutcome.Rendered).missing).isNull()
        assertThat(textOf(rendered.pdf)).contains("Ada").doesNotContain("missing")

        val gaps = query(PreviewInteractiveForm(request.id, session, json("""{"customer": {}}"""))) as FormPreviewOutcome.Rendered
        assertThat(gaps.missing).containsExactlyInAnyOrder("/customer/name", "/invoiceDate")
        assertThat(textOf(gaps.pdf)).contains("missing: customer.name", "missing data")

        val wrong = query(PreviewInteractiveForm(request.id, session, json("""{"customer": {"name": 5}}"""))) as FormPreviewOutcome.Invalid
        assertThat(wrong.wrong.invalidFields.map { it.path }).containsExactly("/customer/name")
        assertThat(wrong.wrong.missingFields).`as`("what is missing would be marked, so it is no reason to refuse").isEmpty()
        assertThat(wrong.missing).`as`("but the form keeps it marked").containsExactly("/invoiceDate")

        assertThat(query(PreviewInteractiveForm(other.id, session, json(complete)))).isNull()
    }

    @Test
    fun `a form on a deployed draft previews with gaps marked, and is still refused when submitted with them`() = withReleasedTemplate { setup ->
        val catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT)
        val environment = EnvironmentId(EnvironmentKey.of("test"), TenantId(setup.tenant.id))
        execute(CreateEnvironment(environment, "Test", production = false))
        execute(DeployCatalogRelease(environment, catalog, query(GetCatalogDraft(catalog))!!.versionId))
        val request = execute(setup.generate("{}", incomplete).copy(environmentId = environment.key))
        assertThat(request.draftId).isNotNull()
        val session = sessionOn(request)

        val gaps = query(PreviewInteractiveForm(request.id, session, json("""{"customer": {}}"""))) as FormPreviewOutcome.Rendered
        assertThat(gaps.missing).containsExactlyInAnyOrder("/customer/name", "/invoiceDate")
        assertThat(textOf(gaps.pdf)).contains("missing: customer.name")
        val whole = query(PreviewInteractiveForm(request.id, session, json(complete))) as FormPreviewOutcome.Rendered
        assertThat(whole.missing).isNull()
        assertThat(textOf(whole.pdf)).contains("Ada").doesNotContain("missing")
        assertThat(query(PreviewInteractiveForm(request.id, session, json("""{"customer": {"name": 5}}""")))).isInstanceOf(FormPreviewOutcome.Invalid::class.java)

        assertThat(execute(SubmitInteractiveForm(request.id, session, json("""{"customer": {}}""")))).isInstanceOf(SubmitFormOutcome.Invalid::class.java)
        assertThat(job(request).status).isEqualTo(RequestStatus.AWAITING_INPUT)
        // What a worker renders with, should such data ever reach it.
        assertThrows<IllegalArgumentException> {
            draftRenderer.render(catalog, setup.template.id, setup.variant.id, json("""{"customer": {}}"""), request.draftId!!, request.generationContext())
        }
    }

    private fun textOf(pdf: ByteArray): String = PdfDocument(PdfReader(ByteArrayInputStream(pdf))).use { doc ->
        (1..doc.numberOfPages).joinToString("\n") { PdfTextExtractor.getTextFromPage(doc.getPage(it)) }
    }.replace(Regex("\\s+"), " ")

    @Test
    fun `previews of wrong values do not count against the form's limit`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", incomplete))
        val session = sessionOn(request)
        repeat(InteractiveFormPreview.PREVIEWS_PER_MINUTE + 1) {
            assertThat(query(PreviewInteractiveForm(request.id, session, json("""{"customer": {"name": 5}}""")))).isInstanceOf(FormPreviewOutcome.Invalid::class.java)
        }
        assertThat(query(PreviewInteractiveForm(request.id, session, json("{}")))).isInstanceOf(FormPreviewOutcome.Rendered::class.java)
    }

    @Test
    fun `a preview that ran out of time says nothing about the data`() = withReleasedTemplate(model = templatePrinting(SLOW)) { setup ->
        val request = execute(setup.generate("{}", incomplete))

        val outcome = query(PreviewInteractiveForm(request.id, sessionOn(request), json(complete)))

        assertThat(outcome).isEqualTo(FormPreviewOutcome.TimedOut)
    }

    @Test
    fun `a preview of a document that can never be made says so`() = withReleasedTemplate(model = templatePrinting("\$pad('x', 500)")) { setup ->
        val request = execute(setup.generate("{}", incomplete))

        val outcome = query(PreviewInteractiveForm(request.id, sessionOn(request), json(complete)))

        assertThat(outcome).isEqualTo(FormPreviewOutcome.Unrenderable)
    }

    @Test
    fun `refused previews count against an allowance no one reaches by typing`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", incomplete))
        val session = sessionOn(request)

        val outcomes = (1..100).map { query(PreviewInteractiveForm(request.id, session, json("""{"customer": {"name": 5}}"""))) }

        // The page waits 1.5 seconds after the last keystroke: 40 a minute at the very most.
        assertThat(outcomes.take(40)).allMatch { it is FormPreviewOutcome.Invalid }
        assertThat(outcomes.last()).isEqualTo(FormPreviewOutcome.Limited)
        val other = execute(setup.generate("{}", incomplete))
        assertThat(query(PreviewInteractiveForm(other.id, sessionOn(other), json("{}")))).`as`("another form").isInstanceOf(FormPreviewOutcome.Rendered::class.java)
    }

    @Test
    fun `a form gets a limited number of previews a minute`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", incomplete))
        val session = sessionOn(request)

        val outcomes = (1..InteractiveFormPreview.PREVIEWS_PER_MINUTE + 1).map { query(PreviewInteractiveForm(request.id, session, json(complete))) }

        assertThat(outcomes.dropLast(1)).allMatch { it is FormPreviewOutcome.Rendered }
        assertThat(outcomes.last()).isEqualTo(FormPreviewOutcome.Limited)
    }

    @Test
    fun `invalid data is refused on the server and the form stays open`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", incomplete))

        val outcome = execute(SubmitInteractiveForm(request.id, sessionOn(request), json("""{"customer": {"name": "Ada"}}""")))

        assertThat(outcome).isInstanceOf(SubmitFormOutcome.Invalid::class.java)
        assertThat((outcome as SubmitFormOutcome.Invalid).analysis.missingFields.map { it.path }).contains("/invoiceDate")
        assertThat(job(request).status).isEqualTo(RequestStatus.AWAITING_INPUT)
    }

    @Test
    fun `a mark outside a standard text is refused at submit, where no document could draw it`() = withReleasedTemplate { setup ->
        execute(SaveFeatureToggle(setup.tenant.id, KnownFeatures.STANDARD_TEXTS, true))
        val request = execute(setup.generate("{}", incomplete))
        val session = sessionOn(request)
        fun remark(node: String) = json("""{"customer": {"name": "Ada"}, "invoiceDate": "2026-11-19", "remark": {"type": "doc", "content": [{"type": "paragraph", "content": [$node]}]}}""")

        val outcome = execute(SubmitInteractiveForm(request.id, session, remark("""{"type": "field", "attrs": {"id": "reason", "label": "Reason"}}""")))

        // Letter data holds values and blanks, never a placeholder's mark: rich text v2 refuses it.
        assertThat(outcome).isInstanceOf(SubmitFormOutcome.Invalid::class.java)
        assertThat((outcome as SubmitFormOutcome.Invalid).analysis.invalidFields.map { it.path })
            .isNotEmpty
            .allMatch { it.startsWith("/remark/") }
        assertThat(job(request).status).isEqualTo(RequestStatus.AWAITING_INPUT)

        val replaced = execute(SubmitInteractiveForm(request.id, session, remark("""{"type": "text", "text": "No permit was needed."}""")))
        assertThat(replaced).isInstanceOf(SubmitFormOutcome.Submitted::class.java)
    }

    @Test
    fun `submitting stores the data, records what the person changed and makes the request pending, once`() = withReleasedTemplate { setup ->
        val request = execute(
            setup.generate(
                """{"customer": {"name": "Ada", "phone": "555"}, "note": "kept"}""",
                InteractiveGeneration(InteractiveTrigger.ALWAYS, returnUrl = "https://suite.test/back?tab=letters"),
            ),
        )
        val submitted = json("""{"customer": {"name": "Ada Lovelace"}, "invoiceDate": "2026-11-19", "note": "kept"}""")

        val session = sessionOn(request)
        val outcome = execute(SubmitInteractiveForm(request.id, session, submitted))

        assertThat(outcome).isEqualTo(
            SubmitFormOutcome.Submitted(
                request.id,
                setup.tenant.id,
                "https://suite.test/back?tab=letters&epistolaRequestId=${request.id.value}&epistolaRequestStatus=pending",
            ),
        )
        val pending = job(request)
        assertThat(pending.status).isIn(RequestStatus.PENDING, RequestStatus.IN_PROGRESS, RequestStatus.COMPLETED)
        assertThat(pending.data).isEqualTo(submitted)
        assertThat(pending.submittedAt).isNotNull()
        val interactive = requireNotNull(pending.interactive)
        assertThat(interactive.url).isNull()
        assertThat(interactive.editedFields).containsExactly("/customer/name", "/customer/phone", "/invoiceDate")

        val again = execute(SubmitInteractiveForm(request.id, session, submitted))
        assertThat(again).isEqualTo(SubmitFormOutcome.Closed(FormOutcome.SUBMITTED, "https://suite.test/back?tab=letters"))
    }

    @Test
    fun `a submitted request renders, and its result carries the data and what was edited`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("""{"customer": {}}""", incomplete))
        execute(SubmitInteractiveForm(request.id, sessionOn(request), json(complete)))

        drainGenerationJobs(setup.tenant.id)
        awaitIdleJobPoller()

        assertThat(job(request).status).isEqualTo(RequestStatus.COMPLETED)
        val line = results(request).single()
        assertThat(line).isEqualTo(ResultLine("COMPLETED", null, hasData = true))
        assertThat(resultEditedFields(request)).containsExactly("/customer/name", "/invoiceDate")
    }

    @Test
    fun `the schema refuses a cancel reason, a submission or result data that contradicts the row`() = withReleasedTemplate { setup ->
        val waiting = execute(setup.generate("""{"customer": {}}""", incomplete))
        val rendered = execute(setup.generate("""{"customer": {}}""", incomplete))
        execute(SubmitInteractiveForm(rendered.id, sessionOn(rendered), json(complete)))
        drainGenerationJobs(setup.tenant.id)
        awaitIdleJobPoller()
        assertThat(results(rendered).single()).isEqualTo(ResultLine("COMPLETED", null, hasData = true))

        // Raw UPDATEs on purpose: no command produces these states, and the schema must refuse them.
        assertThat(refusal("UPDATE document_generation_requests SET cancel_reason = 'CALLER' WHERE id = :id", waiting))
            .contains("chk_requests_cancel_reason_when_cancelled")
        assertThat(refusal("UPDATE document_generation_requests SET submitted_at = NOW() WHERE id = :id", waiting))
            .contains("chk_requests_submitted_not_awaiting")
        assertThat(refusal("UPDATE generation_request_interactions SET expires_at = NULL WHERE request_id = :id", waiting))
            .`as`("a form that asks has an end to its wait").contains("chk_interactions_expires_when_asked")
        assertThat(refusal("UPDATE generation_request_interactions SET caller_data_incomplete = FALSE WHERE request_id = :id", waiting))
            .`as`("a form that stops asking keeps no end to a wait").contains("chk_interactions_expires_when_asked")
        assertThat(refusal("UPDATE generation_results SET cancel_reason = 'CALLER' WHERE request_id = :id", rendered))
            .contains("chk_results_cancel_reason_iff_cancelled")
        assertThat(refusal("UPDATE generation_results SET edited_fields = NULL WHERE request_id = :id", rendered))
            .contains("chk_results_data_with_edited_fields")
    }

    /** The message of the error [sql] fails with on [request]'s rows; fails the test when it succeeds. */
    private fun refusal(sql: String, request: DocumentGenerationRequest): String {
        val error = assertThrows<Exception> {
            jdbi.useHandle<Exception> { handle -> handle.createUpdate(sql).bind("id", request.id.value).execute() }
        }
        return error.message.orEmpty()
    }

    @Test
    fun `deleting the tenant keeps its results for collectors, without the form data they carried`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("""{"customer": {}}""", incomplete))
        execute(SubmitInteractiveForm(request.id, sessionOn(request), json(complete)))
        drainGenerationJobs(setup.tenant.id)
        awaitIdleJobPoller()
        assertThat(results(request).single()).isEqualTo(ResultLine("COMPLETED", null, hasData = true))

        execute(DeleteTenant(setup.tenant.id))

        assertThat(results(request).single()).`as`("the result stays, its data and edited fields go").isEqualTo(ResultLine("COMPLETED", null, hasData = false))
        assertThat(resultEditedFieldsOrNull(request)).isNull()
    }

    @Test
    fun `cancelling on the form records the person and delivers a cancelled result`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", InteractiveGeneration(InteractiveTrigger.INCOMPLETE, returnUrl = "https://suite.test/back")))

        val session = sessionOn(request)
        val outcome = execute(CancelInteractiveForm(request.id, session))

        assertThat(outcome).isEqualTo(
            CancelFormOutcome.Cancelled(request.id, "https://suite.test/back?epistolaRequestId=${request.id.value}&epistolaRequestStatus=cancelled"),
        )
        assertThat(job(request).cancelReason).isEqualTo(CancelReason.USER)
        assertThat(results(request)).containsExactly(ResultLine("CANCELLED", "USER", hasData = false))
        assertThat(query(GetInteractiveForm(request.id, session))).isEqualTo(
            InteractiveFormView.Closed(request.id, setup.tenant.id, FormOutcome.CANCELLED, "https://suite.test/back", pageLocale = "en-US"),
        )
    }

    @Test
    fun `an expired wait closes the form at once, and the sweep cancels the request`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", InteractiveGeneration(InteractiveTrigger.INCOMPLETE, expiresInMinutes = 30)))
        val session = sessionOn(request)

        testClock.advanceBy(Duration.ofMinutes(31))

        // A session never outlives the wait, so the person is out, before the sweep has run.
        assertThat(query(GetInteractiveForm(request.id, session))).isNull()
        assertThat(execute(SubmitInteractiveForm(request.id, session, json(complete)))).isNull()
        assertThat(job(request).interactive?.url).`as`("no link for a wait that has ended").isNull()

        execute(ExpireInteractiveForms())

        val expired = job(request)
        assertThat(expired.status).isEqualTo(RequestStatus.CANCELLED)
        assertThat(expired.cancelReason).isEqualTo(CancelReason.EXPIRED)
        assertThat(results(request)).containsExactly(ResultLine("CANCELLED", "EXPIRED", hasData = false))
    }

    @Test
    fun `the sweep leaves forms that have not expired`() = withReleasedTemplate { setup ->
        val request = execute(setup.generate("{}", InteractiveGeneration(InteractiveTrigger.INCOMPLETE, expiresInMinutes = 60)))

        testClock.advanceBy(Duration.ofMinutes(59))
        execute(ExpireInteractiveForms())

        assertThat(job(request).status).isEqualTo(RequestStatus.AWAITING_INPUT)
    }

    /** A caller authenticated as a new application of [tenant] that allows [urls], with [roles] (every role by default). */
    private fun applicationPrincipal(
        tenant: TenantKey,
        urls: List<String>,
        roles: Set<TenantRole> = TenantRole.entries.toSet(),
        seesAllDocuments: Boolean = false,
    ): EpistolaPrincipal {
        val application = withMediator {
            val id = CreateApplication(tenantKey = tenant, name = "Case system", roles = roles).execute().id
            SetApplicationReturnUrls(tenant, id, urls).execute()
            id
        }
        val userId = UserKey.of(UUID.randomUUID())
        return EpistolaPrincipal(
            userId = userId,
            externalId = "apikey:$userId",
            email = "apikey-$userId@npa.epistola",
            displayName = "Case system",
            tenantMemberships = mapOf(tenant to roles),
            currentTenantId = tenant,
            application = PrincipalApplication(application, seesAllDocuments = seesAllDocuments, ownsUnattributedDocuments = false),
        )
    }

    /** A person (or a bearer token) of [tenant] with [roles], acting for no application: sees every document. */
    private fun personPrincipal(tenant: TenantKey, roles: Set<TenantRole>): EpistolaPrincipal {
        val userId = UserKey.of(UUID.randomUUID())
        return EpistolaPrincipal(
            userId = userId,
            externalId = "person:$userId",
            email = "person-$userId@example.org",
            displayName = "Person",
            tenantMemberships = mapOf(tenant to roles),
            currentTenantId = tenant,
        )
    }

    private fun ThenScope.job(request: DocumentGenerationRequest): DocumentGenerationRequest = requireNotNull(query(GetGenerationJob(request.tenantKey, request.id))).request

    private fun resultEditedFields(request: DocumentGenerationRequest): List<String> = jdbi.withHandle<List<String>, Exception> { handle ->
        handle.createQuery("SELECT jsonb_array_elements_text(edited_fields) FROM generation_results WHERE request_id = :id")
            .bind("id", request.id.value)
            .mapTo(String::class.java)
            .list()
    }

    private data class ResultLine(val status: String, val cancelReason: String?, val hasData: Boolean)

    // Read straight from the table: collect's own query needs a registered consumer node, and the
    // assertion is about what was emitted, not how it is streamed (NdjsonResultStreamTest).
    // Counted straight in the tables: no query reads a form or request of a deleted tenant.
    private fun formRows(request: DocumentGenerationRequest): Int = jdbi.withHandle<Int, Exception> { handle ->
        handle.createQuery("SELECT count(*) FROM generation_request_interactions WHERE request_id = :id").bind("id", request.id.value).mapTo(Int::class.java).one()
    }

    private fun requestRows(request: DocumentGenerationRequest): Int = jdbi.withHandle<Int, Exception> { handle ->
        handle.createQuery("SELECT count(*) FROM document_generation_requests WHERE id = :id").bind("id", request.id.value).mapTo(Int::class.java).one()
    }

    private fun resultEditedFieldsOrNull(request: DocumentGenerationRequest): String? = jdbi.withHandle<String?, Exception> { handle ->
        handle.createQuery("SELECT edited_fields::text FROM generation_results WHERE request_id = :id").bind("id", request.id.value).mapTo(String::class.java).one()
    }

    private fun results(request: DocumentGenerationRequest): List<ResultLine> = jdbi.withHandle<List<ResultLine>, Exception> { handle ->
        handle.createQuery("SELECT status, cancel_reason, data IS NOT NULL AS has_data FROM generation_results WHERE request_id = :id ORDER BY sequence")
            .bind("id", request.id.value)
            .map { rs, _ -> ResultLine(rs.getString("status"), rs.getString("cancel_reason"), rs.getBoolean("has_data")) }
            .list()
    }

    private companion object {
        /** A hundred million steps: past the time one expression gets on any machine. */
        const val SLOW = "\$sum(\$map([1..10000], function(\$i) { \$sum(\$map([1..10000], function(\$j) { \$i * \$j })) }))"
    }
}
