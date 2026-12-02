// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeclaredCatalogDependency
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.commands.UpdateCatalogDependencies
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.EnvironmentId
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.environments.commands.CreateEnvironment
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.testing.AutoConfigureTestHttpClient
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.TestcontainersConfiguration
import app.epistola.suite.testing.UnloggedTablesTestConfiguration
import app.epistola.suite.testing.createApiKey
import app.epistola.suite.testing.default
import app.epistola.suite.testing.publishAndRelease
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withRequiredDataExample
import app.epistola.suite.testing.withoutSystemCatalog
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
import org.springframework.test.context.ActiveProfiles
import java.util.UUID

/**
 * The contract 2.0 operations backed by catalog releases: reading releases, the working copy's
 * changes, deployments with their history, and generating from a named release.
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
    ],
)
@AutoConfigureTestHttpClient
@ActiveProfiles("test")
class ReleasesAndDeploymentsApiIT : IntegrationTestBase() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Autowired
    private lateinit var usage: app.epistola.suite.environments.DeploymentUsage

    @Test
    fun `released versions list newest first with the environments serving them, and one reads by version`() {
        val (tenant, key) = tenantWithTwoReleases()
        val catalog = catalogPath(tenant)
        exchange(HttpMethod.PUT, "${deployments(tenant)}/1.0.0", key)

        val list = exchange(HttpMethod.GET, "$catalog/releases?status=released", key)
        assertThat(list.statusCode).describedAs(list.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<List<String>>(list.body!!, "$.items[*].version")).containsExactly("1.0.1", "1.0.0")
        assertThat(JsonPath.read<List<String>>(list.body!!, "$.items[1].deployedTo")).containsExactly("production")
        assertThat(JsonPath.read<Int>(list.body!!, "$.page.total")).isEqualTo(2)

        val all = exchange(HttpMethod.GET, "$catalog/releases", key)
        assertThat(JsonPath.read<List<String?>>(all.body!!, "$.items[*].version")).`as`("the next version, numbered when released, then the releases").containsExactly(null, "1.0.1", "1.0.0")
        assertThat(JsonPath.read<String>(all.body!!, "$.items[0].status")).isEqualTo("draft")

        val paged = exchange(HttpMethod.GET, "$catalog/releases?status=released&page=1&size=1", key)
        assertThat(JsonPath.read<List<String>>(paged.body!!, "$.items[*].version")).containsExactly("1.0.0")

        val one = exchange(HttpMethod.GET, "$catalog/releases/1.0.1", key)
        assertThat(one.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(one.body!!, "$.status")).isEqualTo("released")
        assertThat(JsonPath.read<List<Any>>(one.body!!, "$.dependencies")).isEmpty()

        val missing = exchange(HttpMethod.GET, "$catalog/releases/9.9.9", key)
        assertThat(missing.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(JsonPath.read<String>(missing.body!!, "$.type")).isEqualTo("https://epistola.app/errors/not-found")
    }

    @Test
    fun `deploying adds a release beside the others, the listing shows both, and undeploying removes one`() {
        val (tenant, key) = tenantWithTwoReleases()
        val env = "/api/tenants/${tenant.value}/environments/production"
        val deployments = deployments(tenant)

        val first = exchange(HttpMethod.PUT, "$deployments/1.0.0", key)
        assertThat(first.statusCode).isEqualTo(HttpStatus.OK)
        val added = exchange(HttpMethod.PUT, "$deployments/1.0.1", key)
        assertThat(added.statusCode).describedAs(added.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(added.body!!, "$.version")).isEqualTo("1.0.1")

        val serves = exchange(HttpMethod.GET, "$env/deployments", key)
        assertThat(JsonPath.read<List<String>>(serves.body!!, "$.items[*].version")).`as`("both served").containsExactly("1.0.1", "1.0.0")

        assertThat(exchange(HttpMethod.DELETE, "$deployments/1.0.1", key).statusCode).isEqualTo(HttpStatus.NO_CONTENT)
        val after = exchange(HttpMethod.GET, "$env/deployments", key)
        assertThat(JsonPath.read<List<String>>(after.body!!, "$.items[*].version")).`as`("the other stays").containsExactly("1.0.0")
        val again = exchange(HttpMethod.DELETE, "$deployments/1.0.1", key)
        assertThat(again.statusCode).`as`("no longer served").isEqualTo(HttpStatus.NOT_FOUND)

        val history = exchange(HttpMethod.GET, "$env/deployment-history", key)
        assertThat(JsonPath.read<List<String>>(history.body!!, "$.items[*].action")).containsExactly("undeployed", "deployed", "deployed")
        assertThat(JsonPath.read<List<String>>(history.body!!, "$.items[*].version")).containsExactly("1.0.1", "1.0.1", "1.0.0")
        assertThat(JsonPath.read<Int>(history.body!!, "$.page.total")).isEqualTo(3)
        val releaseIds = listOf(added, added, first).map { JsonPath.read<String>(it.body!!, "$.releaseId") }
        assertThat(JsonPath.read<List<String>>(history.body!!, "$.items[*].releaseId")).`as`("each event names its release").containsExactlyElementsOf(releaseIds)

        val notDeployable = exchange(HttpMethod.PUT, "$deployments/9.9.9", key)
        assertThat(notDeployable.statusCode).isEqualTo(HttpStatus.CONFLICT)
    }

    @Test
    fun `generation with an environment and a version selector renders the highest served release satisfying it`() {
        val (tenant, key) = tenantWithTwoReleases()
        exchange(HttpMethod.PUT, "${deployments(tenant)}/1.0.0", key)
        exchange(HttpMethod.PUT, "${deployments(tenant)}/1.0.1", key)
        val namespace = withMediator { CatalogApiPaths.namespace(tenant) }
        val body = { version: String? ->
            val selector = version?.let { "\"versionRange\":\"$it\"," }.orEmpty()
            """{"namespace":"$namespace","catalogKey":"default","templateKey":"invoice","variantKey":"${VariantKey.INITIAL.value}",$selector"environmentKey":"production","data":{}}"""
        }
        val rendered = { version: String? ->
            val accepted = exchange(HttpMethod.POST, "/api/tenants/${tenant.value}/documents/generate", key, body(version))
            assertThat(accepted.statusCode).describedAs(accepted.body).isEqualTo(HttpStatus.ACCEPTED)
            // The 202 points at the job (contract `Location`).
            val jobAt = accepted.headers.location!!
            assertThat(jobAt.path).isEqualTo("/api/tenants/${tenant.value}/documents/jobs/${JsonPath.read<String>(accepted.body!!, "$.requestId")}")
            // The job's status names no items; they are listed a page at a time (contract `listGenerationJobItems`).
            val job = exchange(HttpMethod.GET, "${jobAt.path}/items", key)
            val release = JsonPath.read<String>(job.body!!, "$.items[0].version")
            // A release has a version id too, and the item names it (contract `versionId`).
            val releaseId = JsonPath.read<String>(exchange(HttpMethod.GET, withMediator { CatalogApiPaths.version(tenant, version = release) }, key).body!!, "$.releaseId")
            assertThat(JsonPath.read<String?>(job.body!!, "$.items[0].releaseId")).isEqualTo(releaseId)
            release
        }

        assertThat(rendered(null)).isEqualTo("1.0.1")
        assertThat(rendered("<1.0.1")).isEqualTo("1.0.0")

        val none = exchange(HttpMethod.POST, "/api/tenants/${tenant.value}/documents/generate", key, body("^2.0.0"))
        assertThat(none.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(JsonPath.read<String>(none.body!!, "$.type")).isEqualTo("https://epistola.app/errors/not-found")
        // Says what to do, in the words the application uses, and where.
        assertThat(JsonPath.read<String>(none.body!!, "$.detail"))
            .isEqualTo(
                "Environment 'production' serves no published version of catalog 'default' matching ^2.0.0. " +
                    "Deploy one there first: on the environment's page in Epistola, or with deployCatalogVersion.",
            )
    }

    @Test
    fun `a release whose dependency the environment does not serve is deployed, using it implicitly, and deploys it too on request`() {
        val (tenant, key) = tenantWithTwoReleases()
        val version = withMediator {
            val shared = CatalogKey.of("shared")
            CreateCatalog(tenantKey = tenant, id = shared, name = "Shared").execute()
            withoutSystemCatalog(testCatalog(tenant, shared))
            CreateTheme(ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(tenant), shared)), "Brand", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(tenant, shared), catalogVersion = null).execute()
            ReleaseCatalogDraft(testCatalog(tenant, shared), "1.0.0", catalogVersion = null).execute()
            val target = GetCatalog(testCatalog(tenant, shared)).query()!!
            UpdateCatalogDependencies(testCatalog(tenant, CatalogKey.DEFAULT), listOf(DeclaredCatalogDependency(target.registry, target.namespace, "shared", "1.0.0")), catalogVersion = null).execute()
            mediator.releaseNext(CatalogId.default(TenantId(tenant)))
        }

        val env = "/api/tenants/${tenant.value}/environments/production"
        val deployed = exchange(HttpMethod.PUT, "${deployments(tenant)}/$version", key)
        assertThat(deployed.statusCode).describedAs(deployed.body).`as`("what it depends on is used implicitly").isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<List<String>>(exchange(HttpMethod.GET, "$env/deployments", key).body!!, "$.items[*].catalogKey"))
            .`as`("only what was deployed").containsExactly("default")

        val along = exchange(HttpMethod.PUT, "${deployments(tenant)}/$version?includeDependencies=true", key)
        assertThat(along.statusCode).describedAs(along.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(along.body!!, "$.version")).isEqualTo(version)
        val served = exchange(HttpMethod.GET, "$env/deployments", key)
        assertThat(JsonPath.read<List<String>>(served.body!!, "$.items[*].catalogKey")).`as`("deployed explicitly too, on request")
            .containsExactlyInAnyOrder("default", "shared")
    }

    @Test
    fun `a generation request naming a release renders it, and naming an unknown one is refused`() {
        val (tenant, key) = tenantWithTwoReleases()
        val namespace = withMediator { CatalogApiPaths.namespace(tenant) }
        val body = { release: String ->
            """{"namespace":"$namespace","catalogKey":"default","templateKey":"invoice","variantKey":"${VariantKey.INITIAL.value}","versionRange":"$release","data":{}}"""
        }

        val accepted = exchange(HttpMethod.POST, "/api/tenants/${tenant.value}/documents/generate", key, body("1.0.0"))
        assertThat(accepted.statusCode).describedAs(accepted.body).isEqualTo(HttpStatus.ACCEPTED)
        val requestId = JsonPath.read<String>(accepted.body!!, "$.requestId")
        val job = exchange(HttpMethod.GET, "/api/tenants/${tenant.value}/documents/jobs/$requestId/items", key)
        assertThat(JsonPath.read<String>(job.body!!, "$.items[0].version")).`as`("the named release, not the latest").isEqualTo("1.0.0")

        val unknown = exchange(HttpMethod.POST, "/api/tenants/${tenant.value}/documents/generate", key, body("9.9.9"))
        assertThat(unknown.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(JsonPath.read<String>(unknown.body!!, "$.type")).isEqualTo("https://epistola.app/errors/not-found")
    }

    @Test
    fun `the draft's changes show an edit as modified, and marking the draft ready makes it ready`() {
        val (tenant, key) = tenantWithTwoReleases()
        withMediator {
            UpdateVariantContent(variant(tenant), TestTemplateBuilder.buildMinimal(name = "Invoice edited"), catalogVersion = null).execute()
        }
        val draft = withMediator { CatalogApiPaths.version(tenant) }

        val changes = exchange(HttpMethod.GET, "$draft/changes", key)
        assertThat(changes.statusCode).describedAs(changes.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(changes.body!!, "$.base")).isEqualTo("1.0.1")
        assertThat(JsonPath.read<List<String>>(changes.body!!, "$.changes[?(@.key == 'invoice')].change")).containsExactly("modified")

        val ready = exchange(HttpMethod.POST, "$draft/mark-ready", key)
        assertThat(ready.statusCode).describedAs(ready.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<List<String>>(ready.body!!, "$.changes[?(@.key == 'invoice')].change")).containsExactly("ready")
        assertThat(JsonPath.read<Boolean>(ready.body!!, "$.releasable")).isTrue()
    }

    @Test
    fun `a draft deployed to a test environment renders for no version, a range gets a release, and production refuses it`() {
        val (tenant, key) = tenantWithTwoReleases()
        val namespace = withMediator { CatalogApiPaths.namespace(tenant) }
        val environments = "/api/tenants/${tenant.value}/environments"
        exchange(HttpMethod.PUT, "${deployments(tenant)}/1.0.0", key)
        exchange(HttpMethod.PUT, "${deployments(tenant)}/1.0.1", key)
        val generated = { environment: String, range: String? ->
            val selector = range?.let { "\"versionRange\":\"$it\"," }.orEmpty()
            val accepted = exchange(
                HttpMethod.POST,
                "/api/tenants/${tenant.value}/documents/generate",
                key,
                """{"namespace":"$namespace","catalogKey":"default","templateKey":"invoice","variantKey":"${VariantKey.INITIAL.value}","environmentKey":"$environment",$selector"data":{}}""",
            )
            assertThat(accepted.statusCode).describedAs(accepted.body).isEqualTo(HttpStatus.ACCEPTED)
            exchange(HttpMethod.GET, "/api/tenants/${tenant.value}/documents/jobs/${JsonPath.read<String>(accepted.body!!, "$.requestId")}/items", key).body!!
        }
        val next = withMediator { app.epistola.suite.catalog.releases.GetCatalogDraft(testCatalog(tenant, CatalogKey.DEFAULT)).query()!!.versionId }

        // Production serves only releases.
        val marked = exchange(HttpMethod.PATCH, "$environments/production", key, """{"production":true}""")
        assertThat(marked.statusCode).describedAs(marked.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(marked.body!!, "$.name")).`as`("a partial update keeps the name").isEqualTo("Production")
        val refused = exchange(HttpMethod.PUT, "${deployments(tenant)}/$next", key)
        assertThat(refused.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(JsonPath.read<String>(refused.body!!, "$.type")).isEqualTo("https://epistola.app/errors/environment-deployment-refused")
        assertThat(exchange(HttpMethod.PATCH, "$environments/production", key, """{"production":false}""").statusCode).isEqualTo(HttpStatus.OK)

        val deployed = exchange(HttpMethod.PUT, "${deployments(tenant)}/$next", key)
        assertThat(deployed.statusCode).describedAs(deployed.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(deployed.body!!, "$.status")).isEqualTo("draft")
        assertThat(JsonPath.read<String>(deployed.body!!, "$.releaseId")).isEqualTo(next)
        assertThat(JsonPath.read<String>(deployed.body!!, "$.releaseName")).isEqualTo("Next release")
        val fromDraft = generated("production", null)
        assertThat(JsonPath.read<String?>(fromDraft, "$.items[0].version")).isNull()
        assertThat(JsonPath.read<String>(fromDraft, "$.items[0].releaseId")).isEqualTo(next)
        assertThat(JsonPath.read<String>(generated("production", "^1.0.0"), "$.items[0].version")).`as`("a range matches releases only").isEqualTo("1.0.1")
        assertThat(JsonPath.read<String>(exchange(HttpMethod.GET, "$environments/production/deployment-history", key).body!!, "$.items[0].status")).isEqualTo("draft")

        assertThat(exchange(HttpMethod.DELETE, "${deployments(tenant)}/$next", key).statusCode).isEqualTo(HttpStatus.NO_CONTENT)
        assertThat(exchange(HttpMethod.DELETE, "${deployments(tenant)}/$next", key).statusCode).`as`("no longer deployed").isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(JsonPath.read<String>(generated("production", null), "$.items[0].version")).isEqualTo("1.0.1")
    }

    @Test
    fun `a deployment reports its usage, and deploying with replace stops serving the others`() {
        val (tenant, key) = tenantWithTwoReleases()
        val namespace = withMediator { CatalogApiPaths.namespace(tenant) }
        exchange(HttpMethod.PUT, "${deployments(tenant)}/1.0.0", key)
        exchange(HttpMethod.PUT, "${deployments(tenant)}/1.0.1", key)
        val fresh = exchange(HttpMethod.GET, "/api/tenants/${tenant.value}/environments/production/deployments", key).body!!
        assertThat(JsonPath.read<List<Int>>(fresh, "$.items[*].documentsRequested")).containsOnly(0)
        assertThat(JsonPath.read<List<Any?>>(fresh, "$.items[*].lastUsedAt")).containsOnly(null)

        val accepted = exchange(
            HttpMethod.POST,
            "/api/tenants/${tenant.value}/documents/generate",
            key,
            """{"namespace":"$namespace","catalogKey":"default","templateKey":"invoice","variantKey":"${VariantKey.INITIAL.value}","environmentKey":"production","data":{}}""",
        )
        assertThat(accepted.statusCode).describedAs(accepted.body).isEqualTo(HttpStatus.ACCEPTED)
        usage.flush()
        val used = exchange(HttpMethod.GET, "/api/tenants/${tenant.value}/environments/production/deployments", key).body!!
        assertThat(JsonPath.read<List<Int>>(used, "$.items[?(@.version == '1.0.1')].documentsRequested")).containsExactly(1)
        assertThat(JsonPath.read<List<String?>>(used, "$.items[?(@.version == '1.0.1')].lastUsedAt").single()).isNotNull()

        val replaced = exchange(HttpMethod.PUT, "${deployments(tenant)}/1.0.0?replace=true", key)
        assertThat(replaced.statusCode).describedAs(replaced.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<List<String>>(exchange(HttpMethod.GET, "/api/tenants/${tenant.value}/environments/production/deployments", key).body!!, "$.items[*].version"))
            .containsExactly("1.0.0")
    }

    private fun catalogPath(tenant: TenantKey): String = withMediator { CatalogApiPaths.catalog(tenant) }

    /** `…/environments/production/deployments/~/{namespace}/default`: append a release version. */
    private fun deployments(tenant: TenantKey): String {
        val namespace = withMediator { CatalogApiPaths.namespace(tenant) }
        return "/api/tenants/${tenant.value}/environments/production/deployments/~/$namespace/default"
    }

    /** The default catalog with releases 1.0.0 and 1.0.1 of a template `invoice`, and an environment `production`. */
    private fun tenantWithTwoReleases(): Pair<TenantKey, String> = withMediator {
        val tenant = TenantKey.of("rel-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenant, "Release Tenant")
        // A catalog depending on nothing, so its releases and deployments are only its own.
        withoutSystemCatalog(CatalogId.default(TenantId(tenant)))
        CreateEnvironment(EnvironmentId(EnvironmentKey.of("production"), TenantId(tenant)), "Production").execute()
        val variant = variant(tenant)
        CreateDocumentTemplate(variant.templateId, "Invoice", catalogVersion = null).execute().withRequiredDataExample()
        UpdateVariantContent(variant, TestTemplateBuilder.buildMinimal(name = "Invoice"), catalogVersion = null).execute()
        mediator.publishAndRelease(variant)
        mediator.releaseNext(variant.templateId.catalogId)
        tenant to createApiKey(tenant, "rel-it").plaintextKey
    }

    private fun variant(tenant: TenantKey) = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("invoice"), CatalogId.default(TenantId(tenant))))

    private fun exchange(method: HttpMethod, path: String, key: String, body: String? = null) = restTemplate.exchange(path, method, HttpEntity(body, headers(key)), String::class.java)

    private fun headers(apiKey: String): HttpHeaders = HttpHeaders().apply {
        contentType = MediaType.parseMediaType("application/vnd.epistola.v2+json")
        accept = listOf(MediaType.parseMediaType("application/vnd.epistola.v2+json"))
        set(HttpHeaders.USER_AGENT, "epistola-contract/2.0.0 release-it")
        set("X-EP-Node-Id", "test-node-${UUID.randomUUID()}")
        set("Authorization", "ApiKey $apiKey")
    }
}
