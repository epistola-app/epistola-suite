// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.apikeys.commands.CreateApiKey
import app.epistola.suite.applications.commands.CreateApplication
import app.epistola.suite.applications.commands.SetApplicationReturnUrls
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.security.TenantRole
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.testing.AutoConfigureTestHttpClient
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.TestcontainersConfiguration
import app.epistola.suite.testing.UnloggedTablesTestConfiguration
import app.epistola.suite.testing.default
import app.epistola.suite.testing.publishAndRelease
import app.epistola.suite.testing.releaseNext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.SoftAssertions
import org.junit.jupiter.api.Test
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.test.context.ActiveProfiles
import java.util.UUID

/**
 * The caller's `context` on a generation request (contract 2.2, epistola-suite#1590), over HTTP: sent
 * with a request or a batch item, it comes back unchanged on the job's item and on the result line
 * from collect, whatever the status; a request without it gets none back; and a context over a
 * limit is refused, naming the limit and, in a batch, the item. Nothing is cut off.
 */
@Import(
    TestcontainersConfiguration::class,
    UnloggedTablesTestConfiguration::class,
    CollectSmokeSecurityConfig::class,
)
@SpringBootTest(
    classes = [EpistolaSuiteApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    // Documents are really rendered: the poller exists so the test can drain the tenant, and its
    // scheduled tick is pushed out of reach so it never races that drain.
    properties = [
        "epistola.demo.enabled=false",
        "epistola.generation.polling.enabled=true",
        "epistola.generation.polling.interval-ms=3600000",
    ],
)
@AutoConfigureTestHttpClient
@ActiveProfiles("test")
class CallerContextApiIT : IntegrationTestBase() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    private data class Caller(val tenant: TenantKey, val key: String, val namespace: String)

    private val context = """{"caseId": "ZAAK-2026-0042", "notify.reference": "6f1c2a90", "omschrijving": "Besluit op bezwaar – ëë"}"""

    @Test
    fun `a request's context comes back unchanged on its item and its collect line, and one without gets none`() {
        val caller = caller()
        val withContext = requestId(generate(caller, context = context))
        val without = requestId(generate(caller, context = null))

        assertThat(drainGenerationJobs(caller.tenant)).isEqualTo(2)

        val item = exchange(HttpMethod.GET, "/api/tenants/${caller.tenant.value}/documents/jobs/$withContext/items", caller.key).body!!
        assertThat(JsonPath.read<String>(item, "$.items[0].status")).isEqualTo("completed")
        assertThat(JsonPath.read<Map<String, Any?>>(item, "$.items[0].context")).isEqualTo(expectedContext)
        val plainItem = exchange(HttpMethod.GET, "/api/tenants/${caller.tenant.value}/documents/jobs/$without/items", caller.key).body!!
        assertThat(readOptional<Any?>(plainItem, "$.items[0].context")).isNull()

        val lines = collect(caller)
        assertThat(JsonPath.read<Map<String, Any?>>(lines.getValue(withContext), "$.context")).isEqualTo(expectedContext)
        assertThat(readOptional<Any?>(lines.getValue(without), "$.context")).isNull()
    }

    @Test
    fun `each batch item's context comes back on its own collect line`() {
        val caller = caller()
        val items = listOf("""{"caseId": "Z-1"}""", null, """{"caseId": "Z-3", "step": "2"}""").mapIndexed { index, itemContext ->
            val member = itemContext?.let { ""","context":$it""" } ?: ""
            """{"namespace":"${caller.namespace}","catalogKey":"default","templateKey":"letter","variantKey":"${VariantKey.INITIAL.value}","data":{},"correlationId":"item-$index"$member}"""
        }
        val accepted = exchange(HttpMethod.POST, "/api/tenants/${caller.tenant.value}/documents/generate/batch", caller.key, """{"items":[${items.joinToString(",")}]}""")
        assertThat(accepted.statusCode).describedAs(accepted.body).isEqualTo(HttpStatus.ACCEPTED)

        assertThat(drainGenerationJobs(caller.tenant)).isEqualTo(3)

        val byCorrelation = collect(caller).values.associateBy { JsonPath.read<String>(it, "$.correlationId") }
        assertThat(JsonPath.read<Map<String, Any?>>(byCorrelation.getValue("item-0"), "$.context")).isEqualTo(mapOf("caseId" to "Z-1"))
        assertThat(readOptional<Any?>(byCorrelation.getValue("item-1"), "$.context")).isNull()
        assertThat(JsonPath.read<Map<String, Any?>>(byCorrelation.getValue("item-2"), "$.context")).isEqualTo(mapOf("caseId" to "Z-3", "step" to "2"))
    }

    @Test
    fun `a cancelled job's collect line carries its context too`() {
        val caller = caller()
        val requestId = requestId(generate(caller, context = context, interactive = """{"trigger": "always"}"""))

        val cancel = exchange(HttpMethod.DELETE, "/api/tenants/${caller.tenant.value}/documents/jobs/$requestId", caller.key)
        assertThat(cancel.statusCode).describedAs(cancel.body).isEqualTo(HttpStatus.NO_CONTENT)

        val line = collect(caller).getValue(requestId)
        assertThat(JsonPath.read<String>(line, "$.status")).isEqualTo("cancelled")
        assertThat(JsonPath.read<Map<String, Any?>>(line, "$.context")).isEqualTo(expectedContext)
    }

    @Test
    fun `a context at the byte limit is accepted and one byte over is refused as context-too-large`() {
        val caller = caller()
        // 12 members of a 6-character key and a 250-character value: 12 × 256 = 3072 bytes.
        val atLimit = (10..21).associate { "key-$it" to "v".repeat(250) }
        assertThat(generate(caller, context = json(atLimit)).statusCode).isEqualTo(HttpStatus.ACCEPTED)

        // Two bytes in UTF-8, one character: over the bytes, under every length limit.
        val overLimit = atLimit + ("key-10" to "é" + "v".repeat(249))
        val refused = generate(caller, context = json(overLimit))
        assertThat(refused.statusCode).describedAs(refused.body).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(JsonPath.read<String>(refused.body!!, "$.errors[0].field")).isEqualTo("context")
        assertThat(JsonPath.read<String>(refused.body!!, "$.errors[0].code")).isEqualTo("context-too-large")
    }

    @Test
    fun `a context over a member, key or value limit is refused with the constraint it broke`() {
        val caller = caller()
        val cases = listOf(
            json((1..26).associate { "k$it" to "v" }) to ("context" to "max-items"),
            """{"case id": "Z-1"}""" to ("context" to "pattern"),
            json(mapOf("k".repeat(65) to "v")) to ("context" to "max-length"),
            json(mapOf("caseId" to "v".repeat(256))) to ("context.caseId" to "max-length"),
        )
        for ((body, expected) in cases) {
            val refused = generate(caller, context = body)
            assertThat(refused.statusCode).describedAs(refused.body).isEqualTo(HttpStatus.BAD_REQUEST)
            assertThat(JsonPath.read<String>(refused.body!!, "$.errors[0].field")).describedAs(body).isEqualTo(expected.first)
            assertThat(JsonPath.read<String>(refused.body!!, "$.errors[0].code")).describedAs(body).isEqualTo(expected.second)
        }
    }

    @Test
    fun `a batch names the item whose context is refused`() {
        val caller = caller()
        val item = """{"namespace":"${caller.namespace}","catalogKey":"default","templateKey":"letter","variantKey":"${VariantKey.INITIAL.value}","data":{}"""
        val body = """{"items":[$item},$item,"context":{"case id":"Z-1"}}]}"""

        val refused = exchange(HttpMethod.POST, "/api/tenants/${caller.tenant.value}/documents/generate/batch", caller.key, body)

        assertThat(refused.statusCode).describedAs(refused.body).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(JsonPath.read<String>(refused.body!!, "$.errors[0].field")).isEqualTo("items[1].context")
        assertThat(JsonPath.read<String>(refused.body!!, "$.errors[0].code")).isEqualTo("pattern")
    }

    @Test
    fun `a NUL character in a context value or in the data is refused as the caller's, and what they sent is not logged`() {
        val caller = caller()
        val nul = "\\u0000"
        val context = """{"caseId": "$SENT$nul"}"""
        val item = """{"namespace":"${caller.namespace}","catalogKey":"default","templateKey":"letter","variantKey":"${VariantKey.INITIAL.value}""""
        val batch = "/api/tenants/${caller.tenant.value}/documents/generate/batch"
        val single = "/api/tenants/${caller.tenant.value}/documents/generate"
        val bodies = listOf(
            single to """$item,"data":{},"context":$context}""",
            batch to """{"items":[$item,"data":{},"context":$context}]}""",
            single to """$item,"data":{"name":"$SENT$nul"}}""",
            batch to """{"items":[$item,"data":{"name":"$SENT$nul"}}]}""",
        )

        val (answers, logged) = loggedDuring { bodies.map { (path, body) -> exchange(HttpMethod.POST, path, caller.key, body) } }

        val soft = SoftAssertions()
        soft.assertThat(answers.map { it.statusCode.value() }).containsExactly(400, 400, 400, 400)
        soft.assertThat(logged.filter { SENT in it }).`as`("log events that repeat what the caller sent").isEmpty()
        soft.assertAll()
        assertThat(JsonPath.read<String>(answers[0].body!!, "$.errors[0].field")).isEqualTo("context.caseId")
        assertThat(JsonPath.read<String>(answers[1].body!!, "$.errors[0].field")).isEqualTo("items[0].context.caseId")
        assertThat(answers).allSatisfy { assertThat(it.body).doesNotContain(SENT) }
    }

    /** What [block] returns, and every event logged meanwhile, with its stack trace. */
    private fun <T> loggedDuring(block: () -> T): Pair<T, List<String>> {
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as ch.qos.logback.classic.Logger
        val appender = ListAppender<ILoggingEvent>().apply {
            this.context = root.loggerContext
            start()
        }
        root.addAppender(appender)
        val result = try {
            block()
        } finally {
            root.detachAppender(appender)
        }
        return result to appender.list.toList().map { it.formattedMessage + it.throwableProxy?.let(ThrowableProxyUtil::asString).orEmpty() }
    }

    private val expectedContext = mapOf("caseId" to "ZAAK-2026-0042", "notify.reference" to "6f1c2a90", "omschrijving" to "Besluit op bezwaar – ëë")

    private fun json(map: Map<String, String>): String = map.entries.joinToString(",", "{", "}") { (k, v) -> "\"$k\":\"$v\"" }

    private fun requestId(response: ResponseEntity<String>): String {
        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.ACCEPTED)
        return JsonPath.read(response.body!!, "$.requestId")
    }

    private fun generate(caller: Caller, context: String?, interactive: String? = null) = run {
        val contextMember = context?.let { ""","context":$it""" } ?: ""
        val interactiveMember = interactive?.let { ""","interactive":$it""" } ?: ""
        val body = """{"namespace":"${caller.namespace}","catalogKey":"default","templateKey":"letter","variantKey":"${VariantKey.INITIAL.value}","data":{}$contextMember$interactiveMember}"""
        exchange(HttpMethod.POST, "/api/tenants/${caller.tenant.value}/documents/generate", caller.key, body)
    }

    /** The result lines of one collect poll, by request id. */
    private fun collect(caller: Caller): Map<String, String> {
        val response = exchange(HttpMethod.POST, "/api/tenants/${caller.tenant.value}/generation/collect", caller.key, "{}") {
            set(HttpHeaders.ACCEPT_ENCODING, "identity")
        }
        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.OK)
        return response.body!!.trimEnd('\n').split("\n").filterNot { "\"_meta\"" in it }.associateBy { JsonPath.read<String>(it, "$.requestId") }
    }

    /** A tenant with a released template without a data contract, and a key of an application that may generate. */
    private fun caller(): Caller = withMediator {
        val tenant = TenantKey.of("context-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenant, "Context Tenant")
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), CatalogId.default(TenantId(tenant))))
        CreateDocumentTemplate(variant.templateId, "Letter", catalogVersion = null).execute()
        UpdateVariantContent(variant, TestTemplateBuilder.buildMinimal(name = "Letter"), catalogVersion = null).execute()
        mediator.publishAndRelease(variant)
        mediator.releaseNext(variant.templateId.catalogId)
        // For the cancelled line: a job that waits for a form, which the caller then cancels.
        SaveFeatureToggle(tenant, KnownFeatures.INTERACTIVE_GENERATION, true).execute()
        val application = CreateApplication(tenant, "Case system", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).execute()
        SetApplicationReturnUrls(tenant, application.id, listOf("https://cases.example.org")).execute()
        Caller(tenant, CreateApiKey(tenant, "case", applicationId = application.id).execute().plaintextKey, CatalogApiPaths.namespace(tenant))
    }

    private fun exchange(method: HttpMethod, path: String, key: String, body: String? = null, extra: HttpHeaders.() -> Unit = {}) = restTemplate.exchange(path, method, HttpEntity(body, headers(key).apply(extra)), String::class.java)

    private fun headers(apiKey: String): HttpHeaders = HttpHeaders().apply {
        contentType = MediaType.parseMediaType("application/vnd.epistola.v2+json")
        accept = listOf(MediaType.parseMediaType("application/vnd.epistola.v2+json"), MediaType.parseMediaType("application/vnd.epistola.v2+ndjson"))
        set(HttpHeaders.USER_AGENT, "epistola-contract/2.2.0 context-it")
        set("X-EP-Node-Id", "node-${UUID.randomUUID()}")
        set("Authorization", "ApiKey $apiKey")
    }

    private companion object {
        /** Stands for what a caller sends, and is found nowhere else. */
        const val SENT = "Ada-Lovelace-0042"
    }
}
