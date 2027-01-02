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
import app.epistola.suite.generation.collect.domain.Partition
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
import app.epistola.suite.testing.createApiKey
import app.epistola.suite.testing.default
import app.epistola.suite.testing.publishAndRelease
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.withRequiredDataExample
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
import java.time.Duration
import java.util.UUID

private const val IDLE_TIMEOUT_MS = 3_000L

/**
 * #1610 over HTTP: one of two collector nodes stops, the server's idle timeout passes, and the other
 * node polls as the published clients do, repeating its last acknowledgement.
 */
@Import(
    TestcontainersConfiguration::class,
    UnloggedTablesTestConfiguration::class,
    CollectSmokeSecurityConfig::class,
)
@SpringBootTest(
    classes = [EpistolaSuiteApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    // The documents are really generated: the job poller exists so the test can drain the tenant
    // synchronously, and its scheduled tick is pushed out of reach so it never races that drain.
    properties = [
        "epistola.demo.enabled=false",
        "epistola.generation.polling.enabled=true",
        "epistola.generation.polling.interval-ms=3600000",
        // The server's own clock decides when a node is gone, so this is a real wait, kept short.
        "epistola.collect.idle-timeout-ms=$IDLE_TIMEOUT_MS",
    ],
)
@AutoConfigureTestHttpClient
@ActiveProfiles("test")
class CollectRebalanceApiIT : IntegrationTestBase() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Test
    fun `what a stopped node left behind reaches the node that takes over`() {
        val tenant = tenantWithRelease()
        val key = withMediator { createApiKey(tenant, "collector", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).plaintextKey }
        collectPage(tenant, key, "alice")
        val bobs = collectPage(tenant, key, "bob").mine
        val alices = collectPage(tenant, key, "alice").mine
        assertThat(alices).isNotEmpty.doesNotContainAnyElementsOf(bobs)

        val forAlice = generate(tenant, key, routingKeyIn(alices))
        assertThat(drainGenerationJobs(tenant)).isEqualTo(1)
        val forBob = generate(tenant, key, routingKeyIn(bobs))
        assertThat(drainGenerationJobs(tenant)).isEqualTo(1)
        // Alice receives hers and stops before she acknowledges it.
        assertThat(collectPage(tenant, key, "alice").results).containsExactly(forAlice)
        val first = collectPage(tenant, key, "bob")
        assertThat(first.results).containsExactly(forBob)

        // Bob keeps polling with his ack until he has every partition.
        val received = mutableListOf<String>()
        var acknowledged = first.lastSequence!!
        val deadline = System.nanoTime() + Duration.ofMillis(IDLE_TIMEOUT_MS * 5).toNanos()
        var mine: List<Int>
        do {
            val page = collectPage(tenant, key, "bob", acknowledged)
            received += page.results
            page.lastSequence?.let { acknowledged = it }
            mine = page.mine
        } while (mine.size < Partition.TOTAL_PARTITIONS && System.nanoTime() < deadline)
        assertThat(mine).`as`("bob has taken over").hasSize(Partition.TOTAL_PARTITIONS)
        received += collectPage(tenant, key, "bob", acknowledged).results

        assertThat(received).containsExactly(forAlice)
    }

    private fun routingKeyIn(partitions: List<Int>): String = generateSequence(0) { it + 1 }.map { "job-$it" }.first { Partition.partitionFor(it) in partitions }

    private data class CollectPage(val results: List<String>, val lastSequence: Long?, val mine: List<Int>)

    private fun collectPage(tenant: TenantKey, key: String, node: String, acknowledgeUpTo: Long? = null): CollectPage {
        val body = if (acknowledgeUpTo == null) "{}" else """{"acknowledgeUpTo":$acknowledgeUpTo}"""
        val response = exchange(HttpMethod.POST, "/api/tenants/${tenant.value}/generation/collect", key, body) {
            set(HttpHeaders.ACCEPT_ENCODING, "identity")
            set("X-EP-Node-Id", node)
        }
        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.OK)
        val lines = response.body!!.trimEnd('\n').split("\n")
        val meta = lines.single { "\"_meta\"" in it }
        return CollectPage(
            results = lines.filterNot { it == meta }.map { JsonPath.read(it, "$.requestId") },
            lastSequence = JsonPath.read<Number?>(meta, "$.lastSequence")?.toLong(),
            mine = JsonPath.read(meta, "$.partitions.mine"),
        )
    }

    private fun generate(tenant: TenantKey, key: String, routingKey: String): String {
        val namespace = withMediator { CatalogApiPaths.namespace(tenant) }
        val body = """{"namespace":"$namespace","catalogKey":"default","templateKey":"invoice","variantKey":"${VariantKey.INITIAL.value}","routingKey":"$routingKey","data":{}}"""
        val accepted = exchange(HttpMethod.POST, "/api/tenants/${tenant.value}/documents/generate", key, body)
        assertThat(accepted.statusCode).describedAs(accepted.body).isEqualTo(HttpStatus.ACCEPTED)
        return JsonPath.read(accepted.body!!, "$.requestId")
    }

    private fun tenantWithRelease(): TenantKey = withMediator {
        val tenant = TenantKey.of("apps-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenant, "Applications Tenant")
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("invoice"), CatalogId.default(TenantId(tenant))))
        CreateDocumentTemplate(variant.templateId, "Invoice", catalogVersion = null).execute().withRequiredDataExample()
        UpdateVariantContent(variant, TestTemplateBuilder.buildMinimal(name = "Invoice"), catalogVersion = null).execute()
        mediator.publishAndRelease(variant)
        mediator.releaseNext(variant.templateId.catalogId)
        tenant
    }

    private fun exchange(method: HttpMethod, path: String, key: String, body: String? = null, extra: HttpHeaders.() -> Unit = {}) = restTemplate.exchange(path, method, HttpEntity(body, headers(key).apply(extra)), String::class.java)

    private fun headers(apiKey: String): HttpHeaders = HttpHeaders().apply {
        contentType = MediaType.parseMediaType("application/vnd.epistola.v2+json")
        accept = listOf(MediaType.parseMediaType("application/vnd.epistola.v2+json"), MediaType.parseMediaType("application/vnd.epistola.v2+ndjson"), MediaType.APPLICATION_PDF)
        set(HttpHeaders.USER_AGENT, "epistola-contract/2.0.0 applications-it")
        set("X-EP-Node-Id", "node-${UUID.randomUUID()}")
        set("Authorization", "ApiKey $apiKey")
    }
}
