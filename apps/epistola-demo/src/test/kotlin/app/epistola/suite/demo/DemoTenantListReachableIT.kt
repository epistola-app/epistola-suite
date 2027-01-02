// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.demo

import app.epistola.suite.applications.queries.ListApplications
import app.epistola.suite.catalog.namespaces.GetCatalogNamespaceHolding
import app.epistola.suite.catalog.namespaces.ListNamespaceGrants
import app.epistola.suite.catalog.namespaces.NamespaceName
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.queries.ResolveFeatureToggles
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.AutoConfigureTestHttpClient
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.TestcontainersConfiguration
import app.epistola.suite.testing.UnloggedTablesTestConfiguration
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpStatus

/**
 * Guards the trap that demo landing walked into once already.
 *
 * The tenant list **is** `GET /` — there is no `GET /tenants` — and "Switch tenant" in the nav,
 * "Back to tenants" in the platform banner and the error pages' "Back to Home" all point at it. An
 * earlier attempt sent demo users to their own tenant by overriding that route, which made the
 * switcher a no-op and put the shared `demo` tenant out of reach through the UI — the very tenant
 * [DemoLoginMembershipResolver] grants everyone read/write on.
 *
 * Landing is now a post-login decision ([DemoPostLoginTarget]), so `/` stays the list. If a future
 * change moves it back onto the route, this fails.
 */
@Import(
    TestcontainersConfiguration::class,
    UnloggedTablesTestConfiguration::class,
    app.epistola.suite.testing.TestSecurityContextConfiguration::class,
)
@SpringBootTest(
    classes = [EpistolaDemoApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        // The actuator on a random port of its own, not a fixed one shared between contexts.
        "management.server.port=0",
        "epistola.demo.enabled=true",
        "epistola.generation.polling.enabled=false",
    ],
)
@AutoConfigureTestHttpClient
class DemoTenantListReachableIT : IntegrationTestBase() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Test
    fun `the tenant switcher still reaches the tenant list in demo mode`() {
        val response = restTemplate.getForEntity("/", String::class.java)

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.body).contains("<title>Tenants")
    }

    @Test
    fun `the shared demo tenant is reachable`() {
        // DemoLoader seeds it at boot; every demo user is granted read/write on it, so it has to be
        // openable — which, with the list intact, it is.
        val response = restTemplate.getForEntity("/tenants/${DemoLoader.DEMO_TENANT_ID}", String::class.java)

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `no address may show the demo application's forms, as everybody knows its API key`() {
        val application = withMediator { ListApplications(TenantKey.of(DemoLoader.DEMO_TENANT_ID)).query() }.single { it.name == "Demo application" }

        assertThat(application.allowedEmbedOrigins).isEmpty()
        assertThat(application.allowedReturnUrls).isEmpty()
    }

    @Test
    fun `the demo tenant holds its namespace, and its default catalog is named and released there`() {
        val demo = TenantKey.of(DemoLoader.DEMO_TENANT_ID)
        val held = NamespaceName("exchange.epistola.app", DemoLoader.DEMO_NAMESPACE)

        withMediator {
            assertThat(ListNamespaceGrants(demo).query().map { it.name }).contains(held)
            val default = GetCatalog(testCatalog(demo, CatalogKey.DEFAULT)).query()!!
            assertThat(NamespaceName(default.registry, default.namespace)).isEqualTo(held)
            assertThat(GetCatalogNamespaceHolding(testCatalog(demo, CatalogKey.DEFAULT)).query().refusal).`as`("the demo releases its own catalogs").isNull()
        }
    }

    @Test
    fun `the demo tenant has interactive generation on, so its objection decision can ask for a form`() {
        // Here rather than in a class of its own: it needs the demo booted, as this class does, and
        // another booted context costs the suite memory.
        val toggles = withMediator { ResolveFeatureToggles(TenantKey.of(DemoLoader.DEMO_TENANT_ID)).query() }

        assertThat(toggles[KnownFeatures.INTERACTIVE_GENERATION]).isTrue()
    }
}
