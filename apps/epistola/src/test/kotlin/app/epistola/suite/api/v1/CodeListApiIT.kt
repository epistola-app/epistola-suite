// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.api.model.UpdateCodeListRequest
import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.attributes.codelists.commands.CreateCodeList
import app.epistola.suite.attributes.codelists.model.CodeListSource
import app.epistola.suite.catalog.AuthType
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CodeListId
import app.epistola.suite.common.ids.CodeListKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.security.EpistolaPrincipal
import app.epistola.suite.security.TenantRole
import app.epistola.suite.testing.AutoConfigureTestHttpClient
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.TestcontainersConfiguration
import app.epistola.suite.testing.UnloggedTablesTestConfiguration
import app.epistola.suite.testing.createApiKey
import app.epistola.suite.testing.default
import app.epistola.suite.validation.ValidationException
import com.jayway.jsonpath.JsonPath
import com.sun.net.httpserver.HttpServer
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
import org.springframework.test.util.AopTestUtils
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * HTTP-level coverage of the code-list CRUD surface introduced alongside the
 * bundled system catalog. Asserts shape + status codes + readOnly flagging.
 *
 * Domain logic is covered by the mediator-level tests (`CodeListCommandsTest`
 * etc.); this IT specifically verifies the REST controller's mapping,
 * exception translation, and the `system` catalog's read-only enforcement
 * through the API layer.
 */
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
        // The source-credential tests fetch from loopback HTTP fakes.
        "epistola.codelists.allow-http=true",
        "epistola.catalog.outbound.allow-private-networks=true",
    ],
)
@AutoConfigureTestHttpClient
@ActiveProfiles("test")
class CodeListApiIT : IntegrationTestBase() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Autowired
    private lateinit var codeListApi: EpistolaCodeListApi

    /** A loopback source that records the Authorization header of every request it receives. */
    private fun source(seen: MutableList<String?>): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            seen += exchange.requestHeaders.getFirst("Authorization")
            val body = """[{"code":"a","label":"A","sortOrder":1}]""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }

    /**
     * An author re-points a code list whose credential an administrator stored, without giving one.
     * Returns what the [original] and the [moved] sources received when the list was then refreshed.
     *
     * The update goes to the controller itself, past its validation proxy: contract 2.0.0's
     * `sourceUrl` pattern is applied as a whole-string match and refuses every URL (fixed in 2.1.1),
     * which would otherwise hide what the controller does once that contract is in place.
     */
    private fun repointAndRefresh(original: HttpServer, moved: (HttpServer) -> String): Result<Unit> {
        val tenantKey = TenantKey.of("cl-${UUID.randomUUID().toString().take(8)}")
        val authorKey = withMediator {
            createTenant(tenantKey, "CodeList Source Tenant")
            CreateCodeList(
                id = CodeListId(CodeListKey.of("regions"), CatalogId.default(TenantId(tenantKey))),
                displayName = "Regions",
                sourceType = CodeListSource.URL,
                sourceUrl = "http://127.0.0.1:${original.address.port}/regions.json",
                authType = AuthType.BEARER,
                credential = "s3cret-token",
                catalogVersion = null,
            ).execute()
            createApiKey(tenantKey, "author", roles = setOf(TenantRole.CONTENT_VIEWER, TenantRole.CONTENT_AUTHOR)).plaintextKey
        }
        val author = EpistolaPrincipal(
            userId = UserKey.of("00000000-0000-0000-0000-0000000000a4"),
            externalId = "codelist-author",
            email = "author@example.com",
            displayName = "Author",
            tenantMemberships = mapOf(tenantKey to setOf(TenantRole.CONTENT_VIEWER, TenantRole.CONTENT_AUTHOR)),
            currentTenantId = tenantKey,
        )
        val updated = runCatching {
            runAs(author) {
                AopTestUtils.getUltimateTargetObject<EpistolaCodeListApi>(codeListApi).updateCodeList(tenantKey.value, "~", tenantKey.value, "default", "next", "regions", UpdateCodeListRequest(sourceUrl = moved(original)), null)
            }
            Unit
        }
        restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists/regions/refresh",
            HttpMethod.POST,
            HttpEntity<String>(null, baseHeaders(authorKey)),
            String::class.java,
        )
        return updated
    }

    @Test
    fun `re-pointing a code list to another host never sends the stored credential there`() {
        val originalSeen = CopyOnWriteArrayList<String?>()
        val movedSeen = CopyOnWriteArrayList<String?>()
        val original = source(originalSeen)
        val attacker = source(movedSeen)
        try {
            val updated = repointAndRefresh(original) { "http://127.0.0.1:${attacker.address.port}/steal.json" }

            assertThat(movedSeen).noneSatisfy { assertThat(it).contains("s3cret-token") }
            assertThat(updated.exceptionOrNull()).isInstanceOf(ValidationException::class.java)
            assertThat((updated.exceptionOrNull() as ValidationException).field).isEqualTo("credential")
        } finally {
            original.stop(0)
            attacker.stop(0)
        }
    }

    @Test
    fun `moving a code list to another path on the same host keeps its credential`() {
        val seen = CopyOnWriteArrayList<String?>()
        val original = source(seen)
        try {
            val updated = repointAndRefresh(original) { "http://127.0.0.1:${it.address.port}/v2/regions.json" }

            assertThat(updated.isSuccess).isTrue()
            assertThat(seen).contains("Bearer s3cret-token")
        } finally {
            original.stop(0)
        }
    }

    @Test
    fun `list code lists returns system catalog code lists with readOnly=true`() {
        val (tenantKey, key) = seedTenantAndKey()
        val response = restTemplate.exchange(
            "${versionPath(tenantKey, "system")}/code-lists",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        val body = response.body!!
        // Bundled system catalog ships three reserved code lists.
        val slugs: List<String> = JsonPath.read(body, "$.items[*].key")
        assertThat(slugs).contains("bcp-47", "iso-639-1", "iso-3166-1-alpha2")
        // All system catalog rows are read-only at the API layer.
        val readOnlyFlags: List<Boolean> = JsonPath.read(body, "$.items[*].readOnly")
        assertThat(readOnlyFlags).allMatch { it }
        assertThat(body).doesNotContain("catalogType")
    }

    @Test
    fun `get system code list returns full DTO with binding fields`() {
        val (tenantKey, key) = seedTenantAndKey()
        val response = restTemplate.exchange(
            "${versionPath(tenantKey, "system")}/code-lists/iso-639-1",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        val body = response.body!!
        assertThat(JsonPath.read<String>(body, "$.key")).isEqualTo("iso-639-1")
        assertThat(JsonPath.read<String>(body, "$.catalogKey")).isEqualTo("system")
        assertThat(body).doesNotContain("catalogType")
        assertThat(JsonPath.read<Boolean>(body, "$.readOnly")).isTrue
        assertThat(JsonPath.read<String>(body, "$.sourceType")).isEqualTo("inline")
    }

    @Test
    fun `list entries on a system code list returns ISO 639-1 codes, a page at a time`() {
        val (tenantKey, key) = seedTenantAndKey()
        val page = { number: Int ->
            restTemplate.exchange(
                "${versionPath(tenantKey, "system")}/code-lists/iso-639-1/entries?page=$number&size=100",
                HttpMethod.GET,
                HttpEntity<String>(null, baseHeaders(key)),
                String::class.java,
            ).also { assertThat(it.statusCode).isEqualTo(HttpStatus.OK) }.body!!
        }

        val first = page(0)
        val second = page(1)
        val codes: List<String> = JsonPath.read<List<String>>(first, "$.items[*].code") + JsonPath.read<List<String>>(second, "$.items[*].code")
        // ISO 639-1 has ~180 entries; we just spot-check a few well-known ones.
        assertThat(codes).contains("en", "nl", "fr", "de").doesNotHaveDuplicates()
        // Paged in the database: each page says how many there are in all, and the pages hold them all.
        assertThat(JsonPath.read<List<String>>(first, "$.items[*].code")).hasSize(100)
        assertThat(JsonPath.read<Int>(first, "$.page.total")).isEqualTo(codes.size).isGreaterThan(100)
    }

    @Test
    fun `create code list on system catalog returns 409`() {
        val (tenantKey, key) = seedTenantAndKey()
        val body = """
            {
              "key": "should-not-stick",
              "name": "Won't land",
              "sourceType": "inline",
              "entries": [{ "code": "x", "label": "X" }]
            }
        """.trimIndent()
        val response = restTemplate.exchange(
            "${versionPath(tenantKey, "system")}/code-lists",
            HttpMethod.POST,
            HttpEntity(body, baseHeaders(key)),
            String::class.java,
        )
        // Epistola supplies the system catalog, so it cannot be changed here (ADR 0032), surfaced as
        // RFC 9457 problem details.
        assertThat(response.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(response.headers.contentType?.includes(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
        val problem = response.body!!
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/catalog-read-only")
        assertThat(JsonPath.read<String>(problem, "$.title")).isEqualTo("Catalog Read Only")
        assertThat(JsonPath.read<Int>(problem, "$.status")).isEqualTo(409)
        assertThat(JsonPath.read<String>(problem, "$.catalogKey")).isEqualTo("system")
        assertThat(JsonPath.read<String>(problem, "$.instance")).isEqualTo("${versionPath(tenantKey, "system")}/code-lists")
    }

    @Test
    fun `refresh inline code list returns 400 problem details`() {
        val (tenantKey, key) = seedTenantAndKey()
        val createBody = """
            {
              "key": "inline-refresh-test",
              "name": "Inline Refresh Test",
              "sourceType": "inline",
              "entries": [{ "code": "x", "label": "X" }]
            }
        """.trimIndent()
        val createResp = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists",
            HttpMethod.POST,
            HttpEntity(createBody, baseHeaders(key)),
            String::class.java,
        )
        assertThat(createResp.statusCode).isEqualTo(HttpStatus.CREATED)

        val refreshResp = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists/inline-refresh-test/refresh",
            HttpMethod.POST,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )

        assertThat(refreshResp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(refreshResp.headers.contentType?.includes(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
        val problem = refreshResp.body!!
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/bad-request")
        assertThat(JsonPath.read<String>(problem, "$.title")).isEqualTo("Bad Request")
        assertThat(JsonPath.read<Int>(problem, "$.status")).isEqualTo(400)
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/bad-request")
        assertThat(JsonPath.read<String>(problem, "$.instance"))
            .isEqualTo("${versionPath(tenantKey, "default")}/code-lists/inline-refresh-test/refresh")
        assertThat(JsonPath.read<String>(problem, "$.detail")).contains("not refreshed from a source")
        assertThat(problem).doesNotContain("\"details\":")
    }

    @Test
    fun `get missing code list returns 404 problem details`() {
        val (tenantKey, key) = seedTenantAndKey()
        val response = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists/missing-list",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(response.headers.contentType?.includes(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
        val problem = response.body!!
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/not-found")
        assertThat(JsonPath.read<String>(problem, "$.title")).isEqualTo("Not Found")
        assertThat(JsonPath.read<Int>(problem, "$.status")).isEqualTo(404)
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/not-found")
        assertThat(JsonPath.read<String>(problem, "$.tenantKey")).isEqualTo(tenantKey.value)
        assertThat(JsonPath.read<String>(problem, "$.catalogKey")).isEqualTo("default")
        assertThat(JsonPath.read<String>(problem, "$.codeListKey")).isEqualTo("missing-list")
        assertThat(JsonPath.read<String>(problem, "$.instance"))
            .isEqualTo("${versionPath(tenantKey, "default")}/code-lists/missing-list")
    }

    @Test
    fun `create + get + delete code list round-trip on default catalog`() {
        val (tenantKey, key) = seedTenantAndKey()

        // Create
        val createBody = """
            {
              "key": "priorities",
              "name": "Priorities",
              "sourceType": "inline",
              "entries": [
                { "code": "low", "label": "Low", "sortOrder": 1 },
                { "code": "high", "label": "High", "sortOrder": 2 }
              ]
            }
        """.trimIndent()
        val createResp = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists",
            HttpMethod.POST,
            HttpEntity(createBody, baseHeaders(key)),
            String::class.java,
        )
        assertThat(createResp.statusCode).isEqualTo(HttpStatus.CREATED)
        assertThat(JsonPath.read<String>(createResp.body!!, "$.key")).isEqualTo("priorities")
        assertThat(JsonPath.read<Boolean>(createResp.body!!, "$.readOnly")).isFalse

        // Get
        val getResp = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists/priorities",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(getResp.statusCode).isEqualTo(HttpStatus.OK)

        // List entries
        val entriesResp = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists/priorities/entries",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(entriesResp.statusCode).isEqualTo(HttpStatus.OK)
        val codes: List<String> = JsonPath.read(entriesResp.body!!, "$.items[*].code")
        assertThat(codes).containsExactly("low", "high")

        // Delete
        val deleteResp = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists/priorities",
            HttpMethod.DELETE,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(deleteResp.statusCode).isEqualTo(HttpStatus.NO_CONTENT)
    }

    @Test
    fun `update code list entry hidden toggles list visibility`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "visibility-${UUID.randomUUID().toString().take(8)}"
        val createBody = """
            {
              "key": "$slug",
              "name": "Visibility",
              "sourceType": "inline",
              "entries": [
                { "code": "shown", "label": "Shown", "sortOrder": 1 },
                { "code": "legacy", "label": "Legacy", "sortOrder": 2 }
              ]
            }
        """.trimIndent()
        val createResp = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists",
            HttpMethod.POST,
            HttpEntity(createBody, baseHeaders(key)),
            String::class.java,
        )
        assertThat(createResp.statusCode).isEqualTo(HttpStatus.CREATED)

        val hideResp = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists/$slug/entries/legacy/hidden",
            HttpMethod.PATCH,
            HttpEntity("""{"hidden": true}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(hideResp.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(hideResp.body!!, "$.code")).isEqualTo("legacy")
        assertThat(JsonPath.read<Boolean>(hideResp.body!!, "$.hidden")).isTrue

        val visibleEntries = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists/$slug/entries",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(JsonPath.read<List<String>>(visibleEntries.body!!, "$.items[*].code")).containsExactly("shown")

        val allEntries = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists/$slug/entries?includeHidden=true",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(JsonPath.read<List<String>>(allEntries.body!!, "$.items[*].code")).containsExactly("shown", "legacy")

        val showResp = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists/$slug/entries/legacy/hidden",
            HttpMethod.PATCH,
            HttpEntity("""{"hidden": false}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(showResp.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(showResp.body!!, "$.code")).isEqualTo("legacy")
        assertThat(JsonPath.read<Boolean>(showResp.body!!, "$.hidden")).isFalse

        val visibleAgain = restTemplate.exchange(
            "${versionPath(tenantKey, "default")}/code-lists/$slug/entries",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(JsonPath.read<List<String>>(visibleAgain.body!!, "$.items[*].code")).containsExactly("shown", "legacy")
    }

    @Test
    fun `attribute response carries catalog + readOnly + codeListBinding`() {
        val (tenantKey, key) = seedTenantAndKey()
        // `system.locale` is bound to `system/bcp-47` and lives in the SUBSCRIBED
        // catalog — exercises every new field on AttributeDto in one call.
        val response = restTemplate.exchange(
            "${versionPath(tenantKey, "system")}/attributes/locale",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        val body = response.body!!
        assertThat(JsonPath.read<String>(body, "$.key")).isEqualTo("locale")
        assertThat(JsonPath.read<String>(body, "$.catalogKey")).isEqualTo("system")
        assertThat(body).doesNotContain("catalogType")
        assertThat(JsonPath.read<Boolean>(body, "$.readOnly")).isTrue
        // A code list of the attribute's own catalog: bound without an alias (contract `codeListBinding`).
        val binding = JsonPath.read<Map<String, Any?>>(body, "$.codeListBinding")
        assertThat(binding["catalogKey"]).isNull()
        assertThat(binding["key"]).isEqualTo("bcp-47")
    }

    private fun baseHeaders(apiKey: String): HttpHeaders = HttpHeaders().apply {
        contentType = MediaType.parseMediaType("application/vnd.epistola.v2+json")
        accept = listOf(MediaType.parseMediaType("application/vnd.epistola.v2+json"))
        set(HttpHeaders.USER_AGENT, "epistola-contract/0.4.0-SNAPSHOT codelist-it")
        set("X-EP-Node-Id", "test-node-${UUID.randomUUID()}")
        set("Authorization", "ApiKey $apiKey")
    }

    /** The catalog version an address names: the open draft of an authored catalog, the installed release of a subscribed one. */
    private fun versionPath(tenantKey: TenantKey, catalogKey: String): String = withMediator { CatalogApiPaths.version(tenantKey, catalogKey) }

    private fun seedTenantAndKey(): Pair<TenantKey, String> = withMediator {
        val tenantKey = TenantKey.of("cl-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenantKey, "CodeList Tenant")
        val created = createApiKey(tenantKey, "cl-it")
        tenantKey to created.plaintextKey
    }
}
