// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.default
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.web.servlet.resource.ResourceUrlEncodingFilter

class CacheBustingIntegrationTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Autowired
    private lateinit var resourceUrlFilters: List<FilterRegistrationBean<ResourceUrlEncodingFilter>>

    @Test
    fun `only links under the versioned paths are looked up as static files`() {
        // The rewriting itself is the tests below; that page links are skipped is
        // VersionedResourceUrlFilterTest. This is that the application runs that filter, and only it.
        assertThat(resourceUrlFilters.map { it.filter!!::class }).containsExactly(VersionedResourceUrlFilter::class)
    }

    @Test
    fun `rendered HTML contains content-hashed CSS URLs`() = fixture {
        given {
            tenant("Cache Test Tenant")
        }

        whenever {
            restTemplate.getForEntity("/", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)

            val body = response.body!!
            // CSS URLs should contain a content hash: e.g. /css/main-abc123def456.css
            assertThat(body).matches(Regex(".*href=\"/css/main-[a-f0-9]+\\.css\".*", RegexOption.DOT_MATCHES_ALL).toPattern())
            assertThat(body).matches(
                Regex(".*href=\"/design-system/tokens-[a-f0-9]+\\.css\".*", RegexOption.DOT_MATCHES_ALL).toPattern(),
            )
        }
    }

    @Test
    fun `static CSS resources have long-lived Cache-Control headers`() {
        val response = restTemplate.getForEntity("/css/main.css", String::class.java)
        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)

        val cacheControl = response.headers.cacheControl
        assertThat(cacheControl).isNotNull()
        assertThat(cacheControl).contains("max-age=31536000")
        assertThat(cacheControl).contains("public")
    }

    @Test
    fun `static JS resources have long-lived Cache-Control headers`() {
        val response = restTemplate.getForEntity("/js/pdf-preview.js", String::class.java)
        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)

        val cacheControl = response.headers.cacheControl
        assertThat(cacheControl).isNotNull()
        assertThat(cacheControl).contains("max-age=31536000")
        assertThat(cacheControl).contains("public")
    }

    @Test
    fun `the pages that load an editor module name it, and it its chunks, by a versioned address`() {
        val tenant = createTenant("Module Address Tenant")
        val catalog = CatalogId.default(TenantId(tenant.id))
        val template = TemplateId(TemplateKey.of("letter"), catalog)
        withMediator {
            SaveFeatureToggle(tenant.id, KnownFeatures.RESOURCE_RELOCATION, enabled = true).execute()
            CreateDataType(DataTypeId(DataTypeKey.of("address"), catalog), "Address", schema = mapOf("type" to "object"), catalogVersion = null).execute()
            CreateDocumentTemplate(template, "Letter", catalogVersion = null).execute()
        }
        val catalogs = "/tenants/${tenant.id.value}/catalogs"
        val move = "$catalogs/organise/move?resource=dataType:${catalog.address}/address"
        val modules = mapOf(
            "$catalogs/default/data-types/address" to "schema-editor",
            "$catalogs/default/templates/letter/data-contract?edit=true" to "schema-editor",
            "$catalogs/organise" to "catalog-organise",
            move to "catalog-organise",
        ).map { (page, module) -> assertNamesModule(page, restTemplate.getForEntity(page, String::class.java).body!!, module) } +
            assertNamesModule("the move dialog", restTemplate.exchange(move, HttpMethod.GET, HttpEntity<Void>(HttpHeaders().apply { set("HX-Request", "true") }), String::class.java).body!!, "catalog-organise")

        for (address in modules.distinct()) {
            val module = restTemplate.getForEntity(address, String::class.java)
            assertThat(module.statusCode).`as`(address).isEqualTo(HttpStatus.OK)
            val chunks = Regex("""(?:from|import\()\s*["'`]\./([\w.-]+\.js)""").findAll(module.body!!).map { it.groupValues[1] }.toSet()
            assertThat(chunks).`as`("chunks of $address").isNotEmpty().allMatch { Regex("""-[\w-]{8}\.js$""").containsMatchIn(it) }
            chunks.forEach { assertThat(restTemplate.getForEntity("/editor/$it", String::class.java).statusCode).`as`(it).isEqualTo(HttpStatus.OK) }
        }
    }

    /** The address [body] gives for [module], which must carry the file's content hash. */
    private fun assertNamesModule(page: String, body: String, module: String): String {
        val address = Regex("""data-editor-module-url="([^"]*)"""").find(body)?.groupValues?.get(1)
        assertThat(address).`as`("the address of $module on $page").matches("/editor/$module-[0-9a-f]{32}\\.js")
        return address!!
    }

    @Test
    fun `SVG icon references preserve fragment after hashing`() = fixture {
        given {
            tenant("SVG Test Tenant")
        }

        whenever {
            restTemplate.getForEntity("/", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)

            val body = response.body!!
            // SVG sprite references should have hash AND preserve #fragment:
            // e.g. /design-system/icons-abc123.svg#icon-file-text
            assertThat(body).matches(
                Regex(
                    ".*href=\"/design-system/icons-[a-f0-9]+\\.svg#icon-[a-z-]+\".*",
                    RegexOption.DOT_MATCHES_ALL,
                ).toPattern(),
            )
        }
    }
}
