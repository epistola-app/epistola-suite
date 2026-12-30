// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextDataType
import app.epistola.catalog.protocol.TextPlaceholder
import app.epistola.catalog.protocol.TextRole
import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.security.TenantRole
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.AutoConfigureTestHttpClient
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.TestcontainersConfiguration
import app.epistola.suite.testing.UnloggedTablesTestConfiguration
import app.epistola.suite.testing.createApiKey
import app.epistola.suite.testing.default
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.texts.commands.CreateText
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

/** `getTextOptions` answers what a rich-text field offers, to a key that may only generate documents. */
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
class TextOptionsApiIT : IntegrationTestBase() {
    @Autowired
    private lateinit var restTemplate: TestHttpClient

    private val json = ObjectMapper()

    /** A tenant whose default catalog releases a letter offering its texts (one, in English), and a generate-only key. */
    private fun seed(): Pair<TenantKey, String> = withMediator {
        val tenantKey = TenantKey.of("to-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenantKey, "Text options API tenant")
        val catalog = CatalogId.default(TenantId(tenantKey))
        val templateId = TemplateId(TemplateKey.of(TEMPLATE), catalog)
        CreateDataType(DataTypeId(DataTypeKey.of("case"), catalog), "Case", schema = mapOf("type" to "object", "properties" to mapOf("applicant" to mapOf("type" to "string", "title" to "Applicant"))), catalogVersion = null).execute()
        CreateText(
            TextId(TextKey.of("granted"), catalog),
            "Granted",
            roles = mapOf("case" to TextRole("The case", TextDataType("epistola:dataType/case"))),
            placeholders = listOf(TextPlaceholder("applicant", "Applicant", expression = "applicant", role = "case"), TextPlaceholder("reason", "Reason")),
            alternatives = listOf(
                TextAlternative(
                    mapOf("system.locale" to "en"),
                    mapOf(
                        "type" to "doc",
                        "content" to listOf(
                            mapOf(
                                "type" to "paragraph",
                                "content" to listOf(mapOf("type" to "text", "text" to "Granted to "), mapOf("type" to "field", "attrs" to mapOf("id" to "applicant")), mapOf("type" to "text", "text" to ": "), mapOf("type" to "field", "attrs" to mapOf("id" to "reason"))),
                            ),
                        ),
                    ),
                ),
            ),
            catalogVersion = null,
        ).execute()
        CreateDocumentTemplate(id = templateId, name = "Letter", catalogVersion = null).execute()
        val contract = json.readTree(
            """
            { "type": "object", "properties": {
                "case": { "${"$"}ref": "epistola:dataType/case" },
                "decision": {
                  "${"$"}ref": "https://epistola.app/schemas/richtext-block-v2.json",
                  "x-epistola-texts": { "sources": [{}], "roles": { "case": "case" } }
                } } }
            """.trimIndent(),
        ) as ObjectNode
        UpdateDataContract(templateId, dataModel = contract, dataExamples = listOf(DataExample("ada", "Ada", json.readTree("""{ "case": { "applicant": "Ada" } }""") as ObjectNode)), catalogVersion = null).execute()
        mediator.releaseNext(catalog)
        SaveFeatureToggle(tenantKey, KnownFeatures.STANDARD_TEXTS, enabled = true).execute()
        tenantKey to createApiKey(tenantKey, "case-system", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).plaintextKey
    }

    private fun options(tenantKey: TenantKey, apiKey: String, field: String) = restTemplate.exchange(
        "/api/tenants/${tenantKey.value}/documents/text-options",
        HttpMethod.POST,
        HttpEntity(
            """{"namespace": "${withMediator { CatalogApiPaths.namespace(tenantKey) }}", "catalogKey": "default", "templateKey": "$TEMPLATE", "field": "$field", "data": {"case": {"applicant": "Ada Lovelace"}}}""",
            HttpHeaders().apply {
                contentType = MediaType.parseMediaType("application/vnd.epistola.v2+json")
                accept = listOf(MediaType.parseMediaType("application/vnd.epistola.v2+json"), MediaType.APPLICATION_PROBLEM_JSON)
                set(HttpHeaders.USER_AGENT, "epistola-contract/2.2.0 text-options-it")
                set("X-EP-Node-Id", "test-node-${UUID.randomUUID()}")
                set("Authorization", "ApiKey $apiKey")
            },
        ),
        String::class.java,
    )

    @Test
    fun `a generate-only key gets the field's texts, with what the data gives for each placeholder`() {
        val (tenantKey, apiKey) = seed()

        val response = options(tenantKey, apiKey, "decision")

        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.OK)
        val body = response.body!!
        assertThat(JsonPath.read<String>(body, "$.release")).isEqualTo("1.0.0")
        assertThat(JsonPath.read<String>(body, "$.variant")).isEqualTo("initial")
        assertThat(JsonPath.read<String>(body, "$.language")).isEqualTo("en-US")
        assertThat(JsonPath.read<Int>(body, "$.total")).isEqualTo(1)
        assertThat(JsonPath.read<List<String>>(body, "$.texts[*].key")).containsExactly("granted")
        assertThat(JsonPath.read<Map<String, Any?>>(body, "$.texts[0].content[0].content[1]"))
            .isEqualTo(mapOf("type" to "value", "attrs" to mapOf("text" to "granted", "id" to "applicant", "label" to "Applicant")))
        assertThat(JsonPath.read<Map<String, Any?>>(body, "$.texts[0].content[0].content[3]"))
            .isEqualTo(mapOf("type" to "blank", "attrs" to mapOf("label" to "Reason")))
        assertThat(JsonPath.read<List<Map<String, Any?>>>(body, "$.texts[0].placeholders")).containsExactly(
            mapOf("id" to "applicant", "label" to "Applicant", "status" to "found", "value" to "Ada Lovelace"),
            mapOf("id" to "reason", "label" to "Reason", "status" to "blank"),
        )
        assertThat(JsonPath.read<Map<String, Any?>>(body, "$.texts[0].summary")).isEqualTo(mapOf("found" to 1, "missing" to 0, "blanks" to 1))
        assertThat(JsonPath.read<Map<String, Any?>>(body, "$.texts[0].reference")).isEqualTo(mapOf("text" to "granted"))
    }

    @Test
    fun `a field that offers nothing is a validation problem naming it`() {
        val (tenantKey, apiKey) = seed()

        val response = options(tenantKey, apiKey, "case.applicant")

        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(response.body).contains("case.applicant").contains("field")
    }

    private companion object {
        const val TEMPLATE = "letter"
    }
}
