// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.testing.AutoConfigureTestHttpClient
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.TestcontainersConfiguration
import app.epistola.suite.testing.UnloggedTablesTestConfiguration
import app.epistola.suite.testing.createApiKey
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.themes.commands.CreateTheme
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
import org.springframework.http.ResponseEntity
import org.springframework.test.context.ActiveProfiles
import java.util.UUID

/** Themes based on other themes over REST (contract ADR 0015). */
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
class ThemeInheritanceApiIT : IntegrationTestBase() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Test
    fun `a theme is created on a base, read as stored and resolved, and loses its base again`() {
        val (tenant, key) = seedTenantAndKey()
        val catalog = testCatalog(TenantId(tenant), CatalogKey.DEFAULT)
        withMediator { CreateTheme(ThemeId(ThemeKey.of("house"), catalog), "House", documentStyles = mapOf("color" to "#111111", "fontSize" to "10pt"), catalogVersion = null).execute() }
        val themes = "${withMediator { CatalogApiPaths.version(tenant, CatalogKey.DEFAULT.value, "next") }}/themes"

        val created = call(HttpMethod.POST, themes, key, """{"key": "parks", "name": "Parks", "documentStyles": {"color": "#1f5130"}, "basedOn": {"key": "house"}}""")
        assertThat(created.statusCode).`as`(created.body).isEqualTo(HttpStatus.CREATED)
        assertThat(JsonPath.read<String>(created.body!!, "$.basedOn.key")).isEqualTo("house")
        assertThat(readOptional<Any?>(created.body!!, "$.basedOn.catalogKey")).`as`("its own catalog is not named").isNull()

        val stored = call(HttpMethod.GET, "$themes/parks", key, null)
        assertThat(JsonPath.read<Map<String, Any>>(stored.body!!, "$.documentStyles")).isEqualTo(mapOf("color" to "#1f5130"))

        val resolved = call(HttpMethod.GET, "$themes/parks/resolved", key, null)
        assertThat(resolved.statusCode).`as`(resolved.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<Map<String, Any>>(resolved.body!!, "$.theme.documentStyles")).isEqualTo(mapOf("color" to "#1f5130", "fontSize" to "10pt"))
        assertThat(JsonPath.read<List<String>>(resolved.body!!, "$.chain[*].themeKey")).containsExactly("parks", "house")
        assertThat(JsonPath.read<Map<String, Int>>(resolved.body!!, "$.sources")).isEqualTo(mapOf("/documentStyles/color" to 0, "/documentStyles/fontSize" to 1))
        assertThat(readOptional<Any?>(resolved.body!!, "$.chain[0].version")).`as`("a draft has no version").isNull()

        val cycle = call(HttpMethod.PATCH, "$themes/house", key, """{"basedOn": {"key": "parks"}}""")
        assertThat(cycle.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(cycle.body).contains("catalog-theme-base-cycle")

        val inUse = call(HttpMethod.DELETE, "$themes/house", key, null)
        assertThat(inUse.statusCode).isEqualTo(HttpStatus.CONFLICT)

        val both = call(HttpMethod.PATCH, "$themes/parks", key, """{"basedOn": {"key": "house"}, "clearBasedOn": true}""")
        assertThat(both.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)

        val kept = call(HttpMethod.PATCH, "$themes/parks", key, """{"name": "Parks department", "basedOn": null}""")
        assertThat(JsonPath.read<String>(kept.body!!, "$.basedOn.key")).`as`("null keeps it").isEqualTo("house")

        val cleared = call(HttpMethod.PATCH, "$themes/parks", key, """{"clearBasedOn": true}""")
        assertThat(cleared.statusCode).`as`(cleared.body).isEqualTo(HttpStatus.OK)
        assertThat(readOptional<Any?>(cleared.body!!, "$.basedOn")).isNull()
    }

    @Test
    fun `a released theme resolves in its release, which the chain names`() {
        val (tenant, key) = seedTenantAndKey()
        val catalog = testCatalog(TenantId(tenant), CatalogKey.DEFAULT)
        withMediator {
            CreateTheme(ThemeId(ThemeKey.of("house"), catalog), "House", catalogVersion = null).execute()
            CreateTheme(ThemeId(ThemeKey.of("parks"), catalog), "Parks", basedOn = app.epistola.catalog.protocol.CatalogThemeRef("house"), catalogVersion = null).execute()
            MarkCatalogReady(catalog, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()
        }
        val resolved = call(HttpMethod.GET, "${withMediator { CatalogApiPaths.version(tenant, CatalogKey.DEFAULT.value, "1.0.0") }}/themes/parks/resolved", key, null)
        assertThat(resolved.statusCode).`as`(resolved.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<List<String>>(resolved.body!!, "$.chain[*].version")).containsExactly("1.0.0", "1.0.0")
    }

    @Test
    fun `a theme whose base cannot be read reads as stored, and is a conflict resolved`() {
        val (tenant, key) = seedTenantAndKey()
        val catalog = testCatalog(TenantId(tenant), CatalogKey.DEFAULT)
        withMediator {
            CreateTheme(ThemeId(ThemeKey.of("house"), catalog), "House", catalogVersion = null).execute()
            CreateTheme(ThemeId(ThemeKey.of("parks"), catalog), "Parks", basedOn = app.epistola.catalog.protocol.CatalogThemeRef("house"), catalogVersion = null).execute()
            // An import may leave a draft with a cycle; saving one through the API is refused.
            app.epistola.suite.themes.commands.ImportTheme(catalog, catalogVersion = null, slug = "house", name = "House", basedOn = app.epistola.catalog.protocol.CatalogThemeRef("parks")).execute()
        }
        val parks = "${withMediator { CatalogApiPaths.version(tenant, CatalogKey.DEFAULT.value, "next") }}/themes/parks"

        assertThat(call(HttpMethod.GET, parks, key, null).statusCode).isEqualTo(HttpStatus.OK)
        val resolved = call(HttpMethod.GET, "$parks/resolved", key, null)
        assertThat(resolved.statusCode).`as`(resolved.body).isEqualTo(HttpStatus.CONFLICT)
        assertThat(JsonPath.read<String>(resolved.body!!, "$.type")).isEqualTo("https://epistola.app/errors/conflict")
    }

    @Test
    fun `ping says that themes can be based on another`() {
        val (_, key) = seedTenantAndKey()
        val ping = call(HttpMethod.POST, "/api/ping", key, "{}")
        assertThat(ping.statusCode).`as`(ping.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<List<String>>(ping.body!!, "$.details.features")).contains("theme-inheritance")
    }

    private fun call(method: HttpMethod, url: String, apiKey: String, body: String? = null): ResponseEntity<String> = restTemplate.exchange(url, method, HttpEntity(body, headers(apiKey)), String::class.java)

    private fun headers(apiKey: String): HttpHeaders = HttpHeaders().apply {
        contentType = MediaType.parseMediaType("application/vnd.epistola.v2+json")
        accept = listOf(MediaType.parseMediaType("application/vnd.epistola.v2+json"))
        set(HttpHeaders.USER_AGENT, "epistola-contract/0.5.0 update-semantics-it")
        set("X-EP-Node-Id", "test-node-${UUID.randomUUID()}")
        set("Authorization", "ApiKey $apiKey")
    }

    private fun seedTenantAndKey(): Pair<TenantKey, String> = withMediator {
        val tenantKey = TenantKey.of("thm-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenantKey, "Theme Inheritance Tenant")
        tenantKey to createApiKey(tenantKey, "theme-inheritance-it").plaintextKey
    }
}
