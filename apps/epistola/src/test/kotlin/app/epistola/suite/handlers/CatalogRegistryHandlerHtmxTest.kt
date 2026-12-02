// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.catalog.commands.CheckCatalogUpstream
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.ExportCatalogZip
import app.epistola.suite.catalog.commands.ImportCatalogZip
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.queries.ListCatalogReleaseSummaries
import app.epistola.suite.catalog.registry.InstallReleaseFromRegistry
import app.epistola.suite.catalog.registry.PublishReleaseToRegistry
import app.epistola.suite.catalog.releases.ReleaseChannel
import app.epistola.suite.catalog.releases.ReleaseProvenance
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.SharedRegistries
import app.epistola.suite.testing.TEST_TENANT_ROLES_HEADER
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.themes.commands.CreateTheme
import app.epistola.suite.themes.commands.UpdateTheme
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.util.LinkedMultiValueMap

/** The registry route in the UI (alpha), against real `registry:2` registries. */
class CatalogRegistryHandlerHtmxTest : BaseIntegrationTest() {

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun registries(registry: DynamicPropertyRegistry) = SharedRegistries.register(registry)
    }

    @Autowired private lateinit var restTemplate: TestHttpClient

    private fun htmx() = HttpHeaders().apply { set("HX-Request", "true") }

    private fun htmxForm() = htmx().apply { contentType = MediaType.APPLICATION_FORM_URLENCODED }

    private fun form(vararg pairs: Pair<String, String>) = LinkedMultiValueMap<String, String>().apply { pairs.forEach { (k, v) -> add(k, v) } }

    private fun get(url: String) = restTemplate.exchange(url, HttpMethod.GET, HttpEntity<Void>(htmx()), String::class.java)

    private fun post(url: String, vararg pairs: Pair<String, String>) = restTemplate.postForEntity(url, HttpEntity(form(*pairs), htmxForm()), String::class.java)

    /** A tenant with catalog [key] released as 1.0.0, and its namespace. */
    private fun released(name: String, key: String): Pair<TenantKey, String> = withMediator {
        val tenant = createTenant(name).id
        val catalog = CatalogKey.of(key)
        CreateCatalog(tenantKey = tenant, id = catalog, name = name).execute()
        CreateTheme(id = ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(tenant), catalog)), name = "Brand", catalogVersion = null).execute()
        MarkCatalogReady(testCatalog(tenant, catalog), catalogVersion = null).execute()
        ReleaseCatalogDraft(catalog = testCatalog(tenant, catalog), version = "1.0.0", catalogVersion = null).execute()
        tenant to GetCatalog(testCatalog(tenant, catalog)).query()!!.namespace
    }

    @Test
    fun `the catalogs page offers a registry, and the dialog asks for namespace and ID`() {
        val tenant = createTenant("Registry UI page").id

        val page = restTemplate.getForEntity("/tenants/${tenant.value}/catalogs", String::class.java)
        assertThat(page.body).contains("data-testid=\"catalog-registry-open\"")

        val dialog = get("/tenants/${tenant.value}/catalogs/registry")
        assertThat(dialog.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(dialog.body).contains("id=\"registry-get-dialog\"", "badge-alpha", "name=\"namespace\"", "name=\"catalogKey\"")
            .contains("data-testid=\"registry-name\"") // two registries configured: a choice

        val direct = restTemplate.getForEntity("/tenants/${tenant.value}/catalogs/registry", String::class.java)
        assertThat(direct.body).`as`("opened directly: the list with the dialog in it").contains("id=\"catalog-list\"", "id=\"registry-get-dialog\"")
    }

    @Test
    fun `versions are listed and one is installed into the tenant`() {
        val (a, namespace) = released("Registry UI source", "ui-registry")
        withMediator { PublishReleaseToRegistry(testCatalog(a, CatalogKey.of("ui-registry")), "1.0.0", "local").execute() }
        val b = createTenant("Registry UI target").id

        val listed = get("/tenants/${b.value}/catalogs/registry/releases?registry=local&namespace=$namespace&catalogKey=ui-registry")
        assertThat(listed.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(listed.body).contains("id=\"registry-install-form\"", "value=\"1.0.0\"")

        val installed = post("/tenants/${b.value}/catalogs/registry/install", "registry" to "local", "namespace" to namespace, "catalogKey" to "ui-registry", "version" to "1.0.0")
        assertThat(installed.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(installed.headers.getFirst("HX-Trigger")).contains("closeDialog")
        assertThat(installed.body).contains("ui-registry")
        assertThat(withMediator { ListCatalogReleaseSummaries(testCatalog(b, CatalogKey.of("ui-registry"))).query().map { it.version } }).containsExactly("1.0.0")

        val again = get("/tenants/${b.value}/catalogs/registry/releases?registry=local&namespace=$namespace&catalogKey=ui-registry")
        assertThat(again.body).contains("registry-all-present").doesNotContain("id=\"registry-install-form\"")
    }

    @Test
    fun `a newer version in the registry is offered from the catalog list through the registry dialog`() {
        val (a, namespace) = released("Registry UI update", "ui-update")
        val key = CatalogKey.of("ui-update")
        val b = createTenant("Registry UI update target").id
        withMediator {
            PublishReleaseToRegistry(testCatalog(a, key), "1.0.0", "local").execute()
            InstallReleaseFromRegistry(b, "local", namespace, "ui-update", "1.0.0").execute()
            UpdateTheme(ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(a), key)), name = "Brand 1.1", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(a, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(a, key), version = "1.1.0", catalogVersion = null).execute()
            PublishReleaseToRegistry(testCatalog(a, key), "1.1.0", "local").execute()
            CheckCatalogUpstream(testCatalog(b, key)).execute()
        }

        val list = restTemplate.getForEntity("/tenants/${b.value}/catalogs", String::class.java).body!!
        val review = Regex("""<button[^>]*data-testid="catalog-upgrade-review"[^>]*>""").find(list)?.value
        assertThat(review).`as`("the update button").isNotNull()
        assertThat(review).contains("/catalogs/registry?registry=local&amp;namespace=$namespace&amp;catalogKey=ui-update", "hx-target=\"#dialog-mount\"")
        assertThat(list).`as`("no manifest check for a registry catalog").doesNotContain("/ui-update/upgrade-check")
    }

    /**
     * A newer release of a catalog the tenant has is releasing (EPIS-2026-011): without the publisher
     * role the versions are listed with no form and a sentence saying why, and a forged install is
     * refused in words.
     */
    @Test
    fun `without the publisher role a newer release of a catalog here is listed but not offered, and installing it is refused in words`() {
        val (a, namespace) = released("Registry UI no publisher", "ui-nopub")
        val key = CatalogKey.of("ui-nopub")
        val b = createTenant("Registry UI no publisher target").id
        withMediator {
            PublishReleaseToRegistry(testCatalog(a, key), "1.0.0", "local").execute()
            InstallReleaseFromRegistry(b, "local", namespace, "ui-nopub", "1.0.0").execute()
            UpdateTheme(ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(a), key)), name = "Brand 1.1", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(a, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(a, key), version = "1.1.0", catalogVersion = null).execute()
            PublishReleaseToRegistry(testCatalog(a, key), "1.1.0", "local").execute()
        }
        val roles = "CONTENT_VIEWER,CONTENT_AUTHOR,TENANT_ADMINISTRATOR"
        fun withRoles(headers: HttpHeaders) = headers.apply { set(TEST_TENANT_ROLES_HEADER, roles) }

        val listed = restTemplate.exchange(
            "/tenants/${b.value}/catalogs/registry/releases?registry=local&namespace=$namespace&catalogKey=ui-nopub",
            HttpMethod.GET,
            HttpEntity<Void>(withRoles(htmx())),
            String::class.java,
        )
        assertThat(listed.body).contains("data-testid=\"registry-publisher-needed\"", "needs the publisher role")
            .doesNotContain("id=\"registry-install-form\"")

        val installed = restTemplate.postForEntity(
            "/tenants/${b.value}/catalogs/registry/install",
            HttpEntity(form("registry" to "local", "namespace" to namespace, "catalogKey" to "ui-nopub", "version" to "1.1.0"), withRoles(htmxForm())),
            String::class.java,
        )
        assertThat(installed.body).contains("needs the publisher role").doesNotContain("does not have permission")
        assertThat(withMediator { ListCatalogReleaseSummaries(testCatalog(b, key)).query().map { it.version } }).containsExactly("1.0.0")
    }

    @Test
    fun `a catalog the registry does not hold says so, and an install refusal lands in the dialog`() {
        val tenant = createTenant("Registry UI missing").id

        val listed = get("/tenants/${tenant.value}/catalogs/registry/releases?registry=local&namespace=nobody&catalogKey=nothing-here")
        assertThat(listed.body).contains("registry-no-releases")

        val refused = post("/tenants/${tenant.value}/catalogs/registry/install", "registry" to "local", "namespace" to "nobody", "catalogKey" to "nothing-here", "version" to "1.0.0")
        assertThat(refused.statusCode.value()).isEqualTo(422)
        assertThat(refused.body).contains("registry-install-error", "has no release 1.0.0")
    }

    @Test
    fun `a release page offers publishing, and publishing says where it went, once or again`() {
        val (a, namespace) = released("Registry UI publish", "ui-publish")

        val page = restTemplate.getForEntity("/tenants/${a.value}/catalogs/${a.value}/ui-publish/releases/1.0.0", String::class.java)
        assertThat(page.body).contains("data-testid=\"release-registry-publish\"")

        val dialog = get("/tenants/${a.value}/catalogs/${a.value}/ui-publish/registry-publish?version=1.0.0")
        assertThat(dialog.body).contains("id=\"registry-publish-dialog\"", "Publish v1.0.0", "badge-alpha")

        val first = post("/tenants/${a.value}/catalogs/${a.value}/ui-publish/registry-publish", "version" to "1.0.0", "registry" to "local")
        assertThat(first.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(first.body).contains("Published.", "/$namespace/ui-publish:1.0.0")

        val second = post("/tenants/${a.value}/catalogs/${a.value}/ui-publish/registry-publish", "version" to "1.0.0", "registry" to "local")
        assertThat(second.body).contains("had this release already")
    }

    @Test
    fun `a release received under a namespace the tenant does not hold is not offered for publishing, and says why`() {
        val (a, namespace) = released("Registry UI foreign source", "ui-foreign")
        val b = createTenant("Registry UI foreign receiver").id
        withMediator {
            val archive = ExportCatalogZip(testCatalog(a, CatalogKey.of("ui-foreign")), "1.0.0").execute().zipBytes
            ImportCatalogZip(tenantKey = b, zipBytes = archive, provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute()
        }

        val page = restTemplate.getForEntity("/tenants/${b.value}/catalogs/$namespace/ui-foreign/releases/1.0.0", String::class.java)

        assertThat(page.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(page.body)
            .doesNotContain("data-testid=\"release-registry-publish\"")
            .contains("data-testid=\"release-registry-publish-refused\"", "does not hold the namespace $namespace")
    }
}

/** Without a registry configured, nothing of the registry route is offered. */
class CatalogRegistryAbsentHandlerHtmxTest : BaseIntegrationTest() {

    @Autowired private lateinit var restTemplate: TestHttpClient

    @Test
    fun `no registry configured, no registry controls`() {
        val tenant = withMediator {
            val t = createTenant("Registry UI absent").id
            CreateCatalog(tenantKey = t, id = CatalogKey.of("no-registry"), name = "No registry").execute()
            CreateTheme(id = ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(t), CatalogKey.of("no-registry"))), name = "Brand", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(t, CatalogKey.of("no-registry")), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(t, CatalogKey.of("no-registry")), version = "1.0.0", catalogVersion = null).execute()
            t
        }

        assertThat(restTemplate.getForEntity("/tenants/${tenant.value}/catalogs", String::class.java).body).doesNotContain("catalog-registry-open")
        assertThat(restTemplate.getForEntity("/tenants/${tenant.value}/catalogs/${tenant.value}/no-registry/releases/1.0.0", String::class.java).body)
            .doesNotContain("release-registry-publish")
    }
}
