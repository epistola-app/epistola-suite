// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.common.ids.VersionId
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.AutoConfigureTestHttpClient
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.PdfText
import app.epistola.suite.testing.SuppliedRichText
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.TestcontainersConfiguration
import app.epistola.suite.testing.UnloggedTablesTestConfiguration
import app.epistola.suite.testing.createApiKey
import app.epistola.suite.testing.default
import app.epistola.suite.testing.publishAndRelease
import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.util.UUID

@Import(
    TestcontainersConfiguration::class,
    UnloggedTablesTestConfiguration::class,
    CollectSmokeSecurityConfig::class,
)
@SpringBootTest(
    classes = [EpistolaSuiteApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "epistola.demo.enabled=false",
        "epistola.generation.polling.enabled=false",
    ],
)
@AutoConfigureTestHttpClient
@ActiveProfiles("test")
class PreviewDocumentApiIT : IntegrationTestBase() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    private val objectMapper = ObjectMapper()

    @Test
    fun `preview with data that breaks the contract returns each field to fix`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        seedPublishedTemplate(tenantKey)

        val response = preview(tenantKey, apiKey, """{"customer": {"phone": 555}}""")

        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(response.headers.contentType?.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
        val body = response.body!!
        assertThat(JsonPath.read<String>(body, "$.type")).isEqualTo("https://epistola.app/errors/template-data-invalid")
        assertThat(JsonPath.read<Int>(body, "$.status")).isEqualTo(400)

        // The contract's ValidationProblemDetail shape: one entry per field, pointer into the request body.
        assertThat(JsonPath.read<List<String>>(body, "$.errors[*].field"))
            .containsExactly("/data/customer/name", "/data/invoiceDate", "/data/customer/phone")
        assertThat(JsonPath.read<List<Int>>(body, "$.errors[?(@.field == '/data/customer/phone')].rejectedValue"))
            .containsExactly(555)

        // The full analysis, paths as JSON Pointers into `data`.
        assertThat(JsonPath.read<List<String>>(body, "$.missingFields[*].path")).containsExactly("/customer/name", "/invoiceDate")
        assertThat(JsonPath.read<String>(body, "$.missingFields[1].schema.format")).isEqualTo("date")
        assertThat(JsonPath.read<List<String>>(body, "$.invalidFields[*].keyword")).containsExactly("type")
    }

    @Test
    fun `a rejection with only invalid fields has an empty missingFields`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        seedPublishedTemplate(tenantKey)

        val response = preview(tenantKey, apiKey, """{"customer": {"name": 1}, "invoiceDate": "2026-09-22"}""")

        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.BAD_REQUEST)
        val body = objectMapper.readTree(response.body!!)
        assertThat(body.get("missingFields").isEmpty).isTrue()
        assertThat(body.get("invalidFields").values().map { it.get("path").asString() }).containsExactly("/customer/name")
    }

    @Test
    fun `preview with complete data still returns the pdf`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        seedPublishedTemplate(tenantKey)

        val response = preview(tenantKey, apiKey, """{"customer": {"name": "Ada"}, "invoiceDate": "2026-09-22"}""")

        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.OK)
        assertThat(response.headers.contentType).isEqualTo(MediaType.APPLICATION_PDF)
    }

    @Test
    fun `preview prints rich text the caller supplies as typed, not as an expression`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        seedSuppliedRichTextTemplate(tenantKey)

        val response = previewPdf(tenantKey, apiKey, SuppliedRichText.DATA)

        assertThat(response.statusCode).describedAs(response.body?.let { String(it) }).isEqualTo(HttpStatus.OK)
        assertThat(PdfText.of(response.body!!))
            .describedAs("the supplied text, rendered")
            .doesNotContain(SuppliedRichText.SECRET)
            .contains(SuppliedRichText.EXPECTED)
    }

    @Test
    fun `preview of a catalog with no release is a 404 naming the catalog`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        withMediator {
            val templateId = TemplateId(TemplateKey.of(TEMPLATE), CatalogId.default(TenantId(tenantKey)))
            CreateDocumentTemplate(id = templateId, name = "Invoice", catalogVersion = null).execute()
        }

        val response = preview(tenantKey, apiKey, "{}")

        assertThat(response.statusCode.value()).isEqualTo(404)
        assertThat(response.body).contains("errors/not-found").contains("\"catalogKey\":\"default\"")
    }

    @Test
    fun `preview by releaseId renders a released release`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        val version = seedPublishedTemplate(tenantKey)
        val releaseId = JsonPath.read<String>(releaseOf(tenantKey, apiKey, version), "$.releaseId")

        val response = preview(tenantKey, apiKey, COMPLETE_DATA, """"releaseId": "$releaseId"""")

        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.OK)
        assertThat(response.headers.contentType).isEqualTo(MediaType.APPLICATION_PDF)
    }

    @Test
    fun `preview by releaseId renders a draft`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        seedPublishedTemplate(tenantKey)
        val releaseId = JsonPath.read<String>(releaseOf(tenantKey, apiKey, "next"), "$.releaseId")

        val response = preview(tenantKey, apiKey, COMPLETE_DATA, """"releaseId": "$releaseId"""")

        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.OK)
        assertThat(response.headers.contentType).isEqualTo(MediaType.APPLICATION_PDF)
    }

    @Test
    fun `preview by a releaseId the catalog does not have is a 404`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        seedPublishedTemplate(tenantKey)

        val response = preview(tenantKey, apiKey, COMPLETE_DATA, """"releaseId": "zz99zz99"""")

        assertThat(response.statusCode.value()).describedAs(response.body).isEqualTo(404)
        assertThat(response.body).contains("errors/not-found")
    }

    @Test
    fun `preview by releaseId together with a versionRange is a 400`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        val version = seedPublishedTemplate(tenantKey)
        val releaseId = JsonPath.read<String>(releaseOf(tenantKey, apiKey, version), "$.releaseId")

        val response = preview(tenantKey, apiKey, COMPLETE_DATA, """"releaseId": "$releaseId", "versionRange": "$version"""")

        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(response.body).contains("releaseId")
    }

    private fun releaseOf(tenantKey: TenantKey, apiKey: String, release: String): String = restTemplate.exchange(
        "${withMediator { CatalogApiPaths.catalog(tenantKey, "default") }}/releases/$release",
        HttpMethod.GET,
        HttpEntity(
            null,
            HttpHeaders().apply {
                accept = listOf(MediaType.parseMediaType("application/vnd.epistola.v2+json"), MediaType.APPLICATION_PROBLEM_JSON)
                set(HttpHeaders.USER_AGENT, "epistola-contract/1.3.1 preview-it")
                set("X-EP-Node-Id", "test-node-${UUID.randomUUID()}")
                set("Authorization", "ApiKey $apiKey")
            },
        ),
        String::class.java,
    ).also { assertThat(it.statusCode).describedAs(it.body).isEqualTo(HttpStatus.OK) }.body!!

    private fun preview(tenantKey: TenantKey, apiKey: String, data: String, members: String? = null) = restTemplate.exchange(
        "/api/tenants/${tenantKey.value}/documents/preview",
        HttpMethod.POST,
        HttpEntity(
            """{"namespace": "${withMediator { CatalogApiPaths.namespace(tenantKey) }}", "catalogKey": "default", "templateKey": "$TEMPLATE", "data": $data${members?.let { ", $it" }.orEmpty()}}""",
            HttpHeaders().apply {
                contentType = MediaType.parseMediaType("application/vnd.epistola.v2+json")
                accept = listOf(MediaType.APPLICATION_PDF, MediaType.APPLICATION_PROBLEM_JSON)
                set(HttpHeaders.USER_AGENT, "epistola-contract/1.3.1 preview-it")
                set("X-EP-Node-Id", "test-node-${UUID.randomUUID()}")
                set("Authorization", "ApiKey $apiKey")
            },
        ),
        String::class.java,
    )

    private fun previewPdf(tenantKey: TenantKey, apiKey: String, data: String) = restTemplate.exchange(
        "/api/tenants/${tenantKey.value}/documents/preview",
        HttpMethod.POST,
        HttpEntity(
            """{"namespace": "${withMediator { CatalogApiPaths.namespace(tenantKey) }}", "catalogKey": "default", "templateKey": "$TEMPLATE", "data": $data}""",
            HttpHeaders().apply {
                contentType = MediaType.parseMediaType("application/vnd.epistola.v2+json")
                accept = listOf(MediaType.APPLICATION_PDF, MediaType.APPLICATION_PROBLEM_JSON)
                set(HttpHeaders.USER_AGENT, "epistola-contract/1.3.1 preview-it")
                set("X-EP-Node-Id", "test-node-${UUID.randomUUID()}")
                set("Authorization", "ApiKey $apiKey")
            },
        ),
        ByteArray::class.java,
    )

    /** A released template whose one block renders the rich text the caller supplies. */
    private fun seedSuppliedRichTextTemplate(tenantKey: TenantKey) = withMediator {
        val templateId = TemplateId(TemplateKey.of(TEMPLATE), CatalogId.default(TenantId(tenantKey)))
        CreateDocumentTemplate(id = templateId, name = "Supplied", catalogVersion = null).execute()
        UpdateDataContract(
            templateId = templateId,
            dataModel = json(SuppliedRichText.CONTRACT),
            dataExamples = listOf(DataExample("example-1", "Example 1", json(SuppliedRichText.DATA))),
            catalogVersion = null,
        ).execute()
        val variantId = VariantId(VariantKey.INITIAL, templateId)
        UpdateVariantContent(variantId = variantId, templateModel = SuppliedRichText.template(), catalogVersion = null).execute()
        mediator.publishAndRelease(variantId)
    }

    private fun seedPublishedTemplate(tenantKey: TenantKey) = withMediator {
        val templateId = TemplateId(TemplateKey.of(TEMPLATE), CatalogId.default(TenantId(tenantKey)))
        CreateDocumentTemplate(id = templateId, name = "Invoice", catalogVersion = null).execute()
        UpdateDataContract(
            templateId = templateId,
            dataModel = json(
                """
                {"type": "object",
                 "properties": {
                   "customer": {"type": "object", "properties": {"name": {"type": "string"}, "phone": {"type": "string"}}, "required": ["name"]},
                   "invoiceDate": {"type": "string", "format": "date"}
                 },
                 "required": ["customer", "invoiceDate"]}
                """,
            ),
            dataExamples = listOf(
                DataExample("example-1", "Example 1", json("""{"customer": {"name": "Ada"}, "invoiceDate": "2026-09-22"}""")),
            ),
            catalogVersion = null,
        ).execute()
        val variantId = VariantId(VariantKey.INITIAL, templateId)
        UpdateVariantContent(variantId = variantId, templateModel = TestTemplateBuilder.buildMinimal(), catalogVersion = null).execute()
        // Preview renders the catalog's latest release.
        mediator.publishAndRelease(variantId)
    }

    private fun seedTenantAndKey(): Pair<TenantKey, String> = withMediator {
        val tenantKey = TenantKey.of("pv-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenantKey, "Preview API Tenant")
        val created = createApiKey(tenantKey, "pv-it")
        tenantKey to created.plaintextKey
    }

    private fun json(text: String): ObjectNode = objectMapper.readValue(text, ObjectNode::class.java)

    private companion object {
        const val TEMPLATE = "invoice"
        const val COMPLETE_DATA = """{"customer": {"name": "Ada"}, "invoiceDate": "2026-09-22"}"""
    }
}
