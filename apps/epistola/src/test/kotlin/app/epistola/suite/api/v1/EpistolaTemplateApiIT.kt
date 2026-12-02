// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.graph.CatalogResourceType
import app.epistola.suite.catalog.graph.ResourceAddress
import app.epistola.suite.catalog.relocation.MoveCatalogResources
import app.epistola.suite.catalog.relocation.PreviewCatalogResourceMove
import app.epistola.suite.catalog.relocation.movedTo
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.TenantRole
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.UpdateDocumentTemplate
import app.epistola.suite.templates.queries.variants.GetVariantContent
import app.epistola.suite.testing.AutoConfigureTestHttpClient
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.TestNamespaces
import app.epistola.suite.testing.TestcontainersConfiguration
import app.epistola.suite.testing.UnloggedTablesTestConfiguration
import app.epistola.suite.testing.createApiKey
import app.epistola.suite.testing.declares
import app.epistola.suite.testing.default
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.themes.commands.CreateTheme
import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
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
 * HTTP-level coverage of the template REST CRUD surface. Asserts shape,
 * status codes, and basic tenant isolation.
 *
 * Domain logic is covered by mediator-level tests in epistola-core; this IT
 * specifically verifies the REST controller mapping, exception translation,
 * and authentication/authorization through the API layer.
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
class EpistolaTemplateApiIT : IntegrationTestBase() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Test
    fun `create template returns 201 with full DTO`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "test-${randomSuffix()}"

        val body = """{"key": "$slug", "name": "Test Template"}"""
        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity(body, baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.CREATED)
        val json = response.body!!
        assertThat(JsonPath.read<String>(json, "$.key")).isEqualTo(slug)
        assertThat(JsonPath.read<String>(json, "$.name")).isEqualTo("Test Template")
        assertThat(JsonPath.read<String>(json, "$.tenantKey")).isEqualTo(tenantKey.value)
        val variants: List<Any> = JsonPath.read(json, "$.variants")
        assertThat(variants).hasSize(1)
        assertThat(JsonPath.read<Boolean>(json, "$.variants[0].isDefault")).isTrue
        assertThat(JsonPath.read<String>(json, "$.variants[0].status")).`as`("a new template is in no release yet").isEqualTo("new")
        assertThat(JsonPath.read<String>(json, "$.createdAt")).isNotBlank
        assertThat(JsonPath.read<String>(json, "$.lastModified")).isNotBlank
    }

    @Test
    fun `create template with its data contract returns it`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "contract-${randomSuffix()}"

        val body = """{"key": "$slug", "name": "Invoice",
            "dataModel": {"type":"object","properties":{"name":{"type":"string"}},"required":["name"]},
            "dataExamples": [{"key":"ada","name":"Ada","data":{"name":"Ada"}}]}"""
        val response = restTemplate.exchange("${draft(tenantKey)}/templates", HttpMethod.POST, HttpEntity(body, baseHeaders(key)), String::class.java)

        assertThat(response.statusCode).isEqualTo(HttpStatus.CREATED)
        assertThat(JsonPath.read<List<String>>(response.body!!, "$.dataModel.required")).containsExactly("name")
        assertThat(JsonPath.read<List<String>>(response.body!!, "$.dataExamples[*].key")).containsExactly("ada")
        val get = restTemplate.exchange("${draft(tenantKey)}/templates/$slug", HttpMethod.GET, HttpEntity<Void>(baseHeaders(key)), String::class.java)
        assertThat(JsonPath.read<String>(get.body!!, "$.dataModel.properties.name.type")).isEqualTo("string")
    }

    @Test
    fun `create template with examples its data contract refuses returns 422 and creates nothing`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "refused-${randomSuffix()}"

        val body = """{"key": "$slug", "name": "Invoice",
            "dataModel": {"type":"object","properties":{"name":{"type":"string"}},"required":["name"]},
            "dataExamples": [{"key":"nameless","name":"Nameless","data":{}}]}"""
        val response = restTemplate.exchange("${draft(tenantKey)}/templates", HttpMethod.POST, HttpEntity(body, baseHeaders(key)), String::class.java)

        assertThat(response.statusCode.value()).isEqualTo(422)
        assertThat(JsonPath.read<String>(response.body!!, "$.type")).isEqualTo("https://epistola.app/errors/data-model-validation-error")
        val get = restTemplate.exchange("${draft(tenantKey)}/templates/$slug", HttpMethod.GET, HttpEntity<Void>(baseHeaders(key)), String::class.java)
        assertThat(get.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `get template at its pre-move address is not found`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "moved-${randomSuffix()}"
        withMediator {
            CreateCatalog(tenantKey, CatalogKey.of("shared"), "Shared").execute()
            CreateDocumentTemplate(TemplateId(TemplateKey.of(slug), CatalogId.default(TenantId(tenantKey))), "Moved", catalogVersion = null).execute()
            val relocation = app.epistola.suite.testing.testAddress(tenantKey, CatalogResourceType.TEMPLATE, CatalogKey.DEFAULT.value, slug).movedTo(CatalogKey.of("shared"))
            val preview = PreviewCatalogResourceMove(tenantKey, listOf(relocation), catalogVersion = null).query()
            MoveCatalogResources(tenantKey, listOf(relocation), preview.planFingerprint, catalogVersion = null).execute()
        }

        // A move leaves nothing behind: an integration configured against the old address has to be
        // updated. That is the crude move's accepted cost, and why the move preview warns about it.
        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.GET,
            HttpEntity<Void>(baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }

    /** The address a moved template left is free again, like any other unused address. */
    @Test
    fun `creating a template at an address a moved template left succeeds`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "moved-${randomSuffix()}"
        withMediator {
            CreateCatalog(tenantKey, CatalogKey.of("shared"), "Shared").execute()
            CreateDocumentTemplate(TemplateId(TemplateKey.of(slug), CatalogId.default(TenantId(tenantKey))), "Moved", catalogVersion = null).execute()
            val relocation = app.epistola.suite.testing.testAddress(tenantKey, CatalogResourceType.TEMPLATE, CatalogKey.DEFAULT.value, slug).movedTo(CatalogKey.of("shared"))
            val preview = PreviewCatalogResourceMove(tenantKey, listOf(relocation), catalogVersion = null).query()
            MoveCatalogResources(tenantKey, listOf(relocation), preview.planFingerprint, catalogVersion = null).execute()
        }

        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Replacement"}""", baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.CREATED)
        assertThat(JsonPath.read<String>(response.body!!, "$.key")).isEqualTo(slug)
    }

    @Test
    fun `create template with an under-privileged key returns 403 naming the missing permission`() {
        val (tenantKey, viewerKey) = seedTenantAndViewerKey()
        val slug = "denied-${randomSuffix()}"

        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Should Be Denied"}""", baseHeaders(viewerKey)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(response.headers.contentType?.includes(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
        val json = response.body!!
        assertThat(JsonPath.read<String>(json, "$.type")).isEqualTo("https://epistola.app/errors/forbidden")
        assertThat(JsonPath.read<String>(json, "$.title")).isEqualTo("Forbidden")
        assertThat(JsonPath.read<Int>(json, "$.status")).isEqualTo(403)
        // The missing permission is named as the contract's x-required-permissions names it.
        assertThat(JsonPath.read<String>(json, "$.detail")).isEqualTo("Missing required permission: TEMPLATE_EDIT")
        assertThat(JsonPath.read<String>(json, "$.requiredPermission")).isEqualTo("TEMPLATE_EDIT")
        assertThat(JsonPath.read<String>(json, "$.tenantKey")).isEqualTo(tenantKey.value)
        assertThat(JsonPath.read<Map<String, Any?>>(json, "$")).doesNotContainKeys("tenantId", "requiredPlatformRole", "reason")
    }

    @Test
    fun `list templates returns created templates`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "list-${randomSuffix()}"

        // Create a template first
        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "List Test"}""", baseHeaders(key)),
            String::class.java,
        )

        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        val json = response.body!!
        val ids: List<String> = JsonPath.read(json, "$.items[*].key")
        assertThat(ids).contains(slug)
        val names: List<String> = JsonPath.read(json, "$.items[*].name")
        assertThat(names).contains("List Test")
    }

    @Test
    fun `get template returns full DTO`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "get-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Get Test"}""", baseHeaders(key)),
            String::class.java,
        )

        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        val json = response.body!!
        assertThat(JsonPath.read<String>(json, "$.key")).isEqualTo(slug)
        assertThat(JsonPath.read<String>(json, "$.name")).isEqualTo("Get Test")
        assertThat(JsonPath.read<String>(json, "$.tenantKey")).isEqualTo(tenantKey.value)
    }

    @Test
    fun `get template names its own default theme, another catalog's by alias, and none when it has none`() {
        val (tenantKey, key) = seedTenantAndKey()
        val shared = CatalogKey.of("shared-${randomSuffix()}")
        val own = CatalogId.default(TenantId(tenantKey))
        withMediator {
            CreateCatalog(tenantKey = tenantKey, id = shared, name = "Shared").execute()
            val sharedId = testCatalog(tenantKey, shared)
            CreateTheme(ThemeId(ThemeKey.of("brand"), sharedId), "Brand", catalogVersion = null).execute()
            CreateTheme(ThemeId(ThemeKey.of("house"), own), "House", catalogVersion = null).execute()
            declares(own, sharedId)
            for (template in listOf("letter", "offer", "plain")) {
                CreateDocumentTemplate(TemplateId(TemplateKey.of(template), own), template.replaceFirstChar(Char::uppercase), catalogVersion = null).execute()
            }
            UpdateDocumentTemplate(TemplateId(TemplateKey.of("letter"), own), themeId = ThemeKey.of("house"), themeCatalog = own, catalogVersion = null).execute()
            UpdateDocumentTemplate(TemplateId(TemplateKey.of("offer"), own), themeId = ThemeKey.of("brand"), themeCatalog = sharedId, catalogVersion = null).execute()
        }

        fun get(template: String): String {
            val response = restTemplate.exchange("${draft(tenantKey)}/templates/$template", HttpMethod.GET, HttpEntity<String>(null, baseHeaders(key)), String::class.java)
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            return response.body!!
        }

        // A theme of the template's own catalog is named without an alias; optional members without a value are left out.
        assertThat(JsonPath.read<Map<String, Any?>>(get("letter"), "$.theme")).containsExactly(entry("key", "house"))
        assertThat(JsonPath.read<Map<String, Any?>>(get("offer"), "$.theme")).containsOnly(entry("key", "brand"), entry("catalogKey", shared.value))
        assertThat(JsonPath.read<Map<String, Any?>>(get("plain"), "$")).doesNotContainKey("theme")
    }

    @Test
    fun `update template returns updated DTO`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "upd-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Original"}""", baseHeaders(key)),
            String::class.java,
        )

        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity("""{"name": "Updated"}""", baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(response.body!!, "$.name")).isEqualTo("Updated")
    }

    @Test
    fun `update template with dataModel publishes it and subsequent get returns the dataModel`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "dm-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Has Model"}""", baseHeaders(key)),
            String::class.java,
        )

        val dataModel = """{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}"""
        val patch = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity(
                """{"dataModel": $dataModel, "dataExamples": [{"key":"ex1","name":"Example 1","data":{"name":"Ada"}}]}""",
                baseHeaders(key),
            ),
            String::class.java,
        )
        assertThat(patch.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(patch.body!!, "$.dataModel.type")).isEqualTo("object")

        val get = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(get.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(get.body!!, "$.dataModel.type")).isEqualTo("object")
        assertThat(JsonPath.read<String>(get.body!!, "$.dataModel.properties.name.type")).isEqualTo("string")
    }

    @Test
    fun `update template contract without an example returns required example problem`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "required-example-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Required Example"}""", baseHeaders(key)),
            String::class.java,
        )

        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity("""{"dataModel":{"type":"object"}}""", baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(response.headers.contentType?.includes(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
        assertThat(JsonPath.read<String>(response.body!!, "$.type"))
            .isEqualTo("https://epistola.app/errors/validation-error")
        assertThat(JsonPath.read<String>(response.body!!, "$.detail"))
            .isEqualTo("At least one data example is required")
    }

    @Test
    fun `update template with data examples incompatible with dataModel returns 422`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "inv-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Invalid Examples"}""", baseHeaders(key)),
            String::class.java,
        )

        // Schema requires "name"; the example omits it → incompatible.
        val dataModel = """{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}"""
        val examples = """[{"key":"ex1","name":"Bad","data":{"unexpected":"value"}}]"""
        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity("""{"dataModel": $dataModel, "dataExamples": $examples}""", baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode.value()).isEqualTo(422)
        assertThat(response.headers.contentType?.includes(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
        val problem = response.body!!
        assertThat(JsonPath.read<String>(problem, "$.type"))
            .isEqualTo("https://epistola.app/errors/data-model-validation-error")
        assertThat(JsonPath.read<Int>(problem, "$.status")).isEqualTo(422)
        // Keyed by the example's key, not its name (contract 2.0).
        assertThat(JsonPath.read<Map<String, Any>>(problem, "$.validationErrors")).containsOnlyKeys("ex1")
    }

    @Test
    fun `forceUpdate does not bypass data example validation`() {
        // A published contract may never carry examples it would reject, so even
        // forceUpdate=true must not let incompatible examples through.
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "force-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Forced"}""", baseHeaders(key)),
            String::class.java,
        )

        val dataModel = """{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}"""
        val examples = """[{"key":"ex1","name":"Bad","data":{"unexpected":"value"}}]"""
        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity("""{"dataModel": $dataModel, "dataExamples": $examples, "forceUpdate": true}""", baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode.value()).isEqualTo(422)
    }

    @Test
    fun `a breaking schema change is saved to the draft without forceUpdate`() {
        // A draft is never rendered, so no caller can be broken by editing it: what a breaking
        // change costs is decided when the draft is numbered and released (contract ADR 0002).
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "brk-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Breaking"}""", baseHeaders(key)),
            String::class.java,
        )
        restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity(
                """{"dataModel":{"type":"object","properties":{"name":{"type":"string"}}},"dataExamples":[{"key":"ex1","name":"Example 1","data":{"name":"Ada"}}]}""",
                baseHeaders(key),
            ),
            String::class.java,
        )

        // name:string -> name:integer is a breaking type change.
        val breaking = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity(
                """{"dataModel":{"type":"object","properties":{"name":{"type":"integer"}}},"dataExamples":[{"key":"ex1","name":"Example 1","data":{"name":42}}]}""",
                baseHeaders(key),
            ),
            String::class.java,
        )

        assertThat(breaking.statusCode).`as`(breaking.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(breaking.body!!, "$.dataModel.properties.name.type")).isEqualTo("integer")
    }

    @Test
    fun `update template with a breaking schema change succeeds with forceUpdate`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "brkf-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Breaking Forced"}""", baseHeaders(key)),
            String::class.java,
        )
        restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity(
                """{"dataModel":{"type":"object","properties":{"name":{"type":"string"}}},"dataExamples":[{"key":"ex1","name":"Example 1","data":{"name":"Ada"}}]}""",
                baseHeaders(key),
            ),
            String::class.java,
        )

        val breaking =
            """{"dataModel":{"type":"object","properties":{"name":{"type":"integer"}}},"dataExamples":[{"key":"ex1","name":"Example 1","data":{"name":42}}],"forceUpdate":true}"""
        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity(breaking, baseHeaders(key)),
            String::class.java,
        )
        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(response.body!!, "$.dataModel.properties.name.type")).isEqualTo("integer")
    }

    @Test
    fun `a breaking change in the draft does not reach data validation until it is released`() {
        // validate-data checks the release generation renders, not the draft being edited.
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "leak-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "No Leak"}""", baseHeaders(key)),
            String::class.java,
        )
        restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity(
                """{"dataModel":{"type":"object","properties":{"name":{"type":"string"}}},"dataExamples":[{"key":"ex1","name":"Example 1","data":{"name":"Ada"}}]}""",
                baseHeaders(key),
            ),
            String::class.java,
        )
        markReadyAndRelease(tenantKey, key, slug)

        // The next draft takes name:integer.
        val breaking = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity(
                """{"dataModel":{"type":"object","properties":{"name":{"type":"integer"}}},"dataExamples":[{"key":"ex1","name":"Example 1","data":{"name":42}}]}""",
                baseHeaders(key),
            ),
            String::class.java,
        )
        assertThat(breaking.statusCode).`as`(breaking.body).isEqualTo(HttpStatus.OK)

        val validate = restTemplate.exchange(
            "${catalog(tenantKey)}/templates/$slug/validate",
            HttpMethod.POST,
            HttpEntity("""{"data": {"name": "hello"}}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(validate.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<Boolean>(validate.body!!, "$.valid")).`as`("the release still has name:string").isTrue
    }

    @Test
    fun `validate-data fills a required field omitted from its schema default`() {
        // Regression: generation and preview both fall back to a field's `default` when
        // the caller omits it, so this pre-flight check must agree — not reject data that
        // generation would actually accept.
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "default-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Default Value"}""", baseHeaders(key)),
            String::class.java,
        )
        restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity(
                """{"dataModel":{"type":"object","properties":{"discount":{"type":"integer","default":0}},"required":["discount"]},"dataExamples":[{"key":"ex1","name":"Example 1","data":{"discount":5}}]}""",
                baseHeaders(key),
            ),
            String::class.java,
        )
        markReadyAndRelease(tenantKey, key, slug)

        val validate = restTemplate.exchange(
            "${catalog(tenantKey)}/templates/$slug/validate",
            HttpMethod.POST,
            HttpEntity("""{"data": {}}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(validate.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<Boolean>(validate.body!!, "$.valid")).isTrue
    }

    @Test
    fun `delete template returns 204 and subsequent get returns 404`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "del-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Delete Me"}""", baseHeaders(key)),
            String::class.java,
        )

        val deleteResp = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.DELETE,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(deleteResp.statusCode).isEqualTo(HttpStatus.NO_CONTENT)

        val getResp = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(getResp.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(getResp.headers.contentType?.includes(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
        val problem = getResp.body!!
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/not-found")
        assertThat(JsonPath.read<String>(problem, "$.title")).isEqualTo("Not Found")
        assertThat(JsonPath.read<Int>(problem, "$.status")).isEqualTo(404)
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/not-found")
        assertThat(JsonPath.read<String>(problem, "$.templateKey")).isEqualTo(slug)
        assertThat(JsonPath.read<String>(problem, "$.tenantKey")).isEqualTo(tenantKey.value)
        assertThat(JsonPath.read<String>(problem, "$.instance"))
            .isEqualTo("${draft(tenantKey)}/templates/$slug")
    }

    @Test
    fun `get non-existent template returns 404`() {
        val (tenantKey, key) = seedTenantAndKey()

        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/non-existent",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(response.headers.contentType?.includes(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
        val problem = response.body!!
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/not-found")
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/not-found")
        assertThat(JsonPath.read<String>(problem, "$.templateKey")).isEqualTo("non-existent")
    }

    @Test
    fun `delete non-existent template returns 404`() {
        val (tenantKey, key) = seedTenantAndKey()

        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/non-existent",
            HttpMethod.DELETE,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(response.headers.contentType?.includes(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
        val problem = response.body!!
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/not-found")
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/not-found")
        assertThat(JsonPath.read<String>(problem, "$.templateKey")).isEqualTo("non-existent")
    }

    @Test
    fun `unauthenticated request returns 401`() {
        val (tenantKey, _) = seedTenantAndKey()
        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.GET,
            HttpEntity<String>(null, HttpHeaders()),
            String::class.java,
        )
        assertThat(response.statusCode).isIn(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)
    }

    @Test
    fun `tenant isolation prevents cross-tenant access`() {
        // Create tenant A with a template
        val (tenantA, keyA) = seedTenantAndKey()
        val slug = "iso-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantA)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Tenant A Template"}""", baseHeaders(keyA)),
            String::class.java,
        )

        // Create tenant B (separate tenant)
        val (tenantB, keyB) = seedTenantAndKey()

        // Tenant B should not see tenant A's template
        val listResponse = restTemplate.exchange(
            "${draft(tenantB)}/templates",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(keyB)),
            String::class.java,
        )
        assertThat(listResponse.statusCode).isEqualTo(HttpStatus.OK)
        val ids: List<String> = JsonPath.read(listResponse.body!!, "$.items[*].key")
        assertThat(ids).doesNotContain(slug)

        // Tenant B should not be able to get tenant A's template (using B's key on A's URL)
        val getResponse = restTemplate.exchange(
            "${draft(tenantA)}/templates/$slug",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(keyB)),
            String::class.java,
        )
        assertThat(getResponse.statusCode).isIn(HttpStatus.NOT_FOUND, HttpStatus.FORBIDDEN)

        // Tenant B should not be able to access via its own tenant path
        val crossGet = restTemplate.exchange(
            "${draft(tenantB)}/templates/$slug",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(keyB)),
            String::class.java,
        )
        assertThat(crossGet.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `list templates returns empty items for tenant with no templates`() {
        val (tenantKey, key) = seedTenantAndKey()
        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        val items: List<*> = JsonPath.read(response.body!!, "$.items")
        assertThat(items).isEmpty()
    }

    @Test
    fun `list templates with search query filters results`() {
        val (tenantKey, key) = seedTenantAndKey()
        val suffix = randomSuffix()

        // Create two templates with distinct names
        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "alpha-$suffix", "name": "Alpha Template"}""", baseHeaders(key)),
            String::class.java,
        )
        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "beta-$suffix", "name": "Beta Template"}""", baseHeaders(key)),
            String::class.java,
        )

        // Search for "Beta" should only return beta template
        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates?q=Beta",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        val ids: List<String> = JsonPath.read(response.body!!, "$.items[*].key")
        assertThat(ids).containsExactly("beta-$suffix")
    }

    @Test
    fun `list templates is scoped to the requested catalog`() {
        val (tenantKey, key) = seedTenantAndKey()
        val secondCatalog = "second-${randomSuffix()}"
        withMediator {
            CreateCatalog(tenantKey = tenantKey, id = CatalogKey.of(secondCatalog), name = "Second").execute()
        }
        val defaultSlug = "default-${randomSuffix()}"
        val secondSlug = "second-${randomSuffix()}"

        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$defaultSlug", "name": "Default Catalog Template"}""", baseHeaders(key)),
            String::class.java,
        )
        restTemplate.exchange(
            "${draft(tenantKey, secondCatalog)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$secondSlug", "name": "Second Catalog Template"}""", baseHeaders(key)),
            String::class.java,
        )

        val defaultList = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(defaultList.statusCode).isEqualTo(HttpStatus.OK)
        val defaultIds: List<String> = JsonPath.read(defaultList.body!!, "$.items[*].key")
        assertThat(defaultIds).contains(defaultSlug).doesNotContain(secondSlug)

        val secondList = restTemplate.exchange(
            "${draft(tenantKey, secondCatalog)}/templates",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(secondList.statusCode).isEqualTo(HttpStatus.OK)
        val secondIds: List<String> = JsonPath.read(secondList.body!!, "$.items[*].key")
        assertThat(secondIds).contains(secondSlug).doesNotContain(defaultSlug)
    }

    @Test
    fun `upsert and get variant draft round-trip the templateModel`() {
        // Regression for #662: VersionDto-returning endpoints 500'd because the mapper
        // built the strict templateModel field with valueToTree (an ObjectNode) instead
        // of convertValue. Any version carrying a templateModel triggered a
        // ClassCastException. This exercises upsertVariantDraft + getVariantDraft over HTTP.
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "ver-${randomSuffix()}"

        val create = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Version Model"}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(create.statusCode).isEqualTo(HttpStatus.CREATED)
        val variantId = JsonPath.read<String>(create.body!!, "$.variants[0].key")

        val templateModel = """
            {
              "modelVersion": 1,
              "root": "root",
              "nodes": {
                "root": {"id": "root", "type": "root", "slots": ["slot-root"]},
                "text1": {
                  "id": "text1",
                  "type": "text",
                  "slots": [],
                  "props": {
                    "content": {
                      "type": "doc",
                      "content": [{"type": "paragraph", "content": [{"type": "text", "text": "Hello #662"}]}]
                    }
                  }
                }
              },
              "slots": {
                "slot-root": {"id": "slot-root", "nodeId": "root", "name": "children", "children": ["text1"]}
              },
              "themeRef": {"type": "inherit"}
            }
        """.trimIndent()
        val draftUrl =
            "${draft(tenantKey)}/templates/$slug/variants/$variantId/content"

        val upsert = restTemplate.exchange(
            draftUrl,
            HttpMethod.PUT,
            HttpEntity("""{"templateModel": $templateModel}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(upsert.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(upsert.body!!, "$.templateModel.root")).isEqualTo("root")
        assertThat(
            JsonPath.read<String>(
                upsert.body!!,
                "$.templateModel.nodes.text1.props.content.content[0].content[0].text",
            ),
        )
            .isEqualTo("Hello #662")

        val get = restTemplate.exchange(
            draftUrl,
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(get.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<Int>(get.body!!, "$.templateModel.modelVersion")).isEqualTo(1)
        assertThat(JsonPath.read<String>(get.body!!, "$.templateModel.root")).isEqualTo("root")
        assertThat(
            JsonPath.read<String>(
                get.body!!,
                "$.templateModel.nodes.text1.props.content.content[0].content[0].text",
            ),
        )
            .isEqualTo("Hello #662")
    }

    @Test
    fun `updating a variant working copy with a javascript expression is rejected`() {
        // JavaScript expressions are no longer evaluated; the contract still lists the enum value,
        // so the API must refuse it rather than store a template that can never render.
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "js-${randomSuffix()}"

        val create = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "JavaScript Model"}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(create.statusCode).isEqualTo(HttpStatus.CREATED)
        val variantId = JsonPath.read<String>(create.body!!, "$.variants[0].key")

        val templateModel = """
            {
              "modelVersion": 1,
              "root": "root",
              "nodes": {
                "root": {"id": "root", "type": "root", "slots": ["slot-root"]},
                "cond": {
                  "id": "cond",
                  "type": "conditional",
                  "slots": ["slot-cond"],
                  "props": {"condition": {"raw": "while(true){}", "language": "javascript"}}
                }
              },
              "slots": {
                "slot-root": {"id": "slot-root", "nodeId": "root", "name": "children", "children": ["cond"]},
                "slot-cond": {"id": "slot-cond", "nodeId": "cond", "name": "body", "children": []}
              },
              "themeRef": {"type": "inherit"}
            }
        """.trimIndent()

        val rejected = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug/variants/$variantId/content",
            HttpMethod.PUT,
            HttpEntity("""{"templateModel": $templateModel}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(rejected.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(JsonPath.read<String>(rejected.body!!, "$.type"))
            .isEqualTo("https://epistola.app/errors/validation-error")
        assertThat(rejected.body!!).contains("JavaScript expressions are no longer supported")
    }

    @Test
    fun `a variant's working copy is new, then ready when marked, released when released, modified when edited`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "wc-life-${randomSuffix()}"

        val create = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Working Copy Lifecycle"}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(create.statusCode).isEqualTo(HttpStatus.CREATED)
        val variantId = JsonPath.read<String>(create.body!!, "$.variants[0].key")
        val firstDraft = draft(tenantKey)
        fun contentUrl(version: String) = "$version/templates/$slug/variants/$variantId/content"
        restTemplate.exchange(
            "$firstDraft/templates/$slug",
            HttpMethod.PATCH,
            HttpEntity("""{"dataExamples":[{"key":"ex1","name":"Example 1","data":{}}]}""", baseHeaders(key)),
            String::class.java,
        )
        fun status(version: String): String = JsonPath.read(
            restTemplate.exchange(contentUrl(version), HttpMethod.GET, HttpEntity<String>(null, baseHeaders(key)), String::class.java).body!!,
            "$.status",
        )

        assertThat(status(firstDraft)).`as`("never released, never marked ready").isEqualTo("new")

        val ready = restTemplate.exchange(
            contentUrl(firstDraft).removeSuffix("/content") + "/mark-ready",
            HttpMethod.POST,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(ready.statusCode).`as`(ready.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(ready.body!!, "$.status")).isEqualTo("ready")

        val release = restTemplate.exchange(
            "$firstDraft/release",
            HttpMethod.POST,
            HttpEntity("{}", baseHeaders(key)),
            String::class.java,
        )
        assertThat(release.statusCode).`as`(release.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(release.body!!, "$.release.version")).isEqualTo("1.0.0")
        assertThat(JsonPath.read<Map<String, Any>>(release.body!!, "$")).`as`("the next version continues; nothing is opened").doesNotContainKey("openedDraft")
        // The release has its own address, by number; the next version stays at `next` and continues.
        val releasedVersion = firstDraft.replace("/releases/next", "/releases/1.0.0")
        assertThat(firstDraft).endsWith("/releases/next")
        assertThat(status(releasedVersion)).`as`("the released version").isEqualTo("released")
        val nextDraft = draft(tenantKey)
        assertThat(nextDraft).isEqualTo(firstDraft)
        assertThat(status(nextDraft)).`as`("the next version, unchanged since the release").isEqualTo("released")

        val editReleased = restTemplate.exchange(
            contentUrl(releasedVersion),
            HttpMethod.PUT,
            HttpEntity("""{"templateModel": ${validTemplateModel("body", "edited")}}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(editReleased.statusCode).`as`("a released version does not change").isEqualTo(HttpStatus.CONFLICT)

        val edit = restTemplate.exchange(
            contentUrl(nextDraft),
            HttpMethod.PUT,
            HttpEntity("""{"templateModel": ${validTemplateModel("body", "edited")}}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(edit.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(edit.body!!, "$.status")).isEqualTo("modified")

        val variant = restTemplate.exchange(
            "$nextDraft/templates/$slug/variants/$variantId",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(JsonPath.read<String>(variant.body!!, "$.status")).`as`("the variant reports the same status").isEqualTo("modified")
    }

    @Test
    fun `cyclic draft model is rejected and previous model is retained`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "cycle-${randomSuffix()}"

        val create = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Cycle Guard"}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(create.statusCode).isEqualTo(HttpStatus.CREATED)
        val variantId = JsonPath.read<String>(create.body!!, "$.variants[0].key")
        val draftUrl = "${draft(tenantKey)}/templates/$slug/variants/$variantId/content"

        val validModel = """
            {
              "modelVersion": 1,
              "root": "root",
              "nodes": {
                "root": {"id": "root", "type": "root", "slots": ["root-slot"]},
                "body": {
                  "id": "body",
                  "type": "text",
                  "slots": [],
                  "props": {
                    "content": {
                      "type": "doc",
                      "content": [{"type": "paragraph", "content": [{"type": "text", "text": "retained"}]}]
                    }
                  }
                }
              },
              "slots": {
                "root-slot": {"id": "root-slot", "nodeId": "root", "name": "children", "children": ["body"]}
              },
              "themeRef": {"type": "inherit"}
            }
        """.trimIndent()
        val valid = restTemplate.exchange(
            draftUrl,
            HttpMethod.PUT,
            HttpEntity("""{"templateModel": $validModel}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(valid.statusCode).isEqualTo(HttpStatus.OK)

        val cyclicModel = """
            {
              "modelVersion": 1,
              "root": "root",
              "nodes": {
                "root": {"id": "root", "type": "root", "slots": ["root-slot"]},
                "body": {
                  "id": "body",
                  "type": "text",
                  "slots": [],
                  "props": {
                    "content": {
                      "type": "doc",
                      "content": [{"type": "paragraph", "content": [{"type": "text", "text": "bad"}]}]
                    }
                  }
                }
              },
              "slots": {
                "root-slot": {"id": "root-slot", "nodeId": "root", "name": "children", "children": ["body", "root"]}
              },
              "themeRef": {"type": "inherit"}
            }
        """.trimIndent()
        val rejected = restTemplate.exchange(
            draftUrl,
            HttpMethod.PUT,
            HttpEntity("""{"templateModel": $cyclicModel}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(rejected.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(JsonPath.read<String>(rejected.body!!, "$.type"))
            .isEqualTo("https://epistola.app/errors/validation-error")

        val getDraft = restTemplate.exchange(
            draftUrl,
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(getDraft.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(
            JsonPath.read<String>(
                getDraft.body!!,
                "$.templateModel.nodes.body.props.content.content[0].content[0].text",
            ),
        )
            .isEqualTo("retained")
    }

    @Test
    fun `non-synthetic root draft model is rejected and previous model is retained`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "root-shape-${randomSuffix()}"

        val create = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Root Shape Guard"}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(create.statusCode).isEqualTo(HttpStatus.CREATED)
        val variantId = JsonPath.read<String>(create.body!!, "$.variants[0].key")
        val draftUrl = "${draft(tenantKey)}/templates/$slug/variants/$variantId/content"

        val valid = restTemplate.exchange(
            draftUrl,
            HttpMethod.PUT,
            HttpEntity("""{"templateModel": ${validTemplateModel("body", "retained-root")}}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(valid.statusCode).isEqualTo(HttpStatus.OK)

        val containerRootModel = """
            {
              "modelVersion": 1,
              "root": "root",
              "nodes": {
                "root": {"id": "root", "type": "container", "slots": ["root-slot"]},
                "body": {
                  "id": "body",
                  "type": "text",
                  "slots": [],
                  "props": {
                    "content": {
                      "type": "doc",
                      "content": [{"type": "paragraph", "content": [{"type": "text", "text": "bad-root"}]}]
                    }
                  }
                }
              },
              "slots": {
                "root-slot": {"id": "root-slot", "nodeId": "root", "name": "children", "children": ["body"]}
              },
              "themeRef": {"type": "inherit"}
            }
        """.trimIndent()
        val rejected = restTemplate.exchange(
            draftUrl,
            HttpMethod.PUT,
            HttpEntity("""{"templateModel": $containerRootModel}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(rejected.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(JsonPath.read<String>(rejected.body!!, "$.type"))
            .isEqualTo("https://epistola.app/errors/validation-error")

        val getDraft = restTemplate.exchange(
            draftUrl,
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(getDraft.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(
            JsonPath.read<String>(
                getDraft.body!!,
                "$.templateModel.nodes.body.props.content.content[0].content[0].text",
            ),
        )
            .isEqualTo("retained-root")
    }

    @Test
    fun `unsupported draft node type is rejected before it can be retained`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "unknown-node-${randomSuffix()}"

        val create = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Unknown Node"}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(create.statusCode).isEqualTo(HttpStatus.CREATED)
        val variantId = JsonPath.read<String>(create.body!!, "$.variants[0].key")
        val draftUrl = "${draft(tenantKey)}/templates/$slug/variants/$variantId/content"

        val model = """
            {
              "modelVersion": 1,
              "root": "root",
              "nodes": {
                "root": {"id": "root", "type": "root", "slots": ["root-slot"]},
                "mystery": {"id": "mystery", "type": "unknown-component-69", "slots": []}
              },
              "slots": {
                "root-slot": {"id": "root-slot", "nodeId": "root", "name": "children", "children": ["mystery"]}
              },
              "themeRef": {"type": "inherit"}
            }
        """.trimIndent()

        val rejected = restTemplate.exchange(
            draftUrl,
            HttpMethod.PUT,
            HttpEntity("""{"templateModel": $model}""", baseHeaders(key)),
            String::class.java,
        )

        assertThat(rejected.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(JsonPath.read<String>(rejected.body!!, "$.type"))
            .isEqualTo("https://epistola.app/errors/validation-error")
    }

    @Test
    fun `concurrent working-copy operations do not return server errors or duplicate drafts`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "race-${randomSuffix()}"

        val create = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Race Guard"}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(create.statusCode).isEqualTo(HttpStatus.CREATED)
        val variantId = JsonPath.read<String>(create.body!!, "$.variants[0].key")
        val draftUrl = "${draft(tenantKey)}/templates/$slug/variants/$variantId/content"

        val executor = java.util.concurrent.Executors.newFixedThreadPool(6)
        val start = java.util.concurrent.CountDownLatch(1)
        try {
            val futures = (0 until 24).map { index ->
                executor.submit(
                    java.util.concurrent.Callable {
                        start.await()
                        when (index % 4) {
                            0 -> restTemplate.exchange(
                                draftUrl,
                                HttpMethod.PUT,
                                HttpEntity("""{"templateModel": ${validTemplateModel("body-$index", "text-$index")}}""", baseHeaders(key)),
                                String::class.java,
                            )

                            1 -> restTemplate.exchange(
                                draftUrl.removeSuffix("/content") + "/mark-ready",
                                HttpMethod.POST,
                                HttpEntity<String>(null, baseHeaders(key)),
                                String::class.java,
                            )

                            else -> restTemplate.exchange(
                                draftUrl,
                                HttpMethod.GET,
                                HttpEntity<String>(null, baseHeaders(key)),
                                String::class.java,
                            )
                        }
                    },
                )
            }
            start.countDown()
            val responses = futures.map { it.get(20, java.util.concurrent.TimeUnit.SECONDS) }

            assertThat(responses.map { it.statusCode }.filter { it.is5xxServerError }).isEmpty()
            assertThat(responses.map { it.statusCode }).allSatisfy { status ->
                assertThat(status).isIn(
                    HttpStatus.OK,
                    HttpStatus.CREATED,
                    HttpStatus.NO_CONTENT,
                    HttpStatus.NOT_FOUND,
                    HttpStatus.CONFLICT,
                    HttpStatus.BAD_REQUEST,
                )
            }
        } finally {
            executor.shutdownNow()
        }

        // Concurrent edits and marks leave the variant with one readable working model.
        val model = withMediator {
            GetVariantContent(variantId = VariantId(VariantKey.of(variantId), TemplateId(TemplateKey.of(slug), CatalogId.default(TenantId(tenantKey)))), catalogVersion = null).query()
        }
        assertThat(model).isNotNull()
    }

    /**
     * #631: variant title is required. Contract 0.12.0 makes `CreateVariantRequest.title` a
     * required non-null string, so the two rejection paths differ and both are pinned here:
     * an **omitted** title fails Jackson binding (the DTO field is non-null) and never reaches
     * `CreateVariant`, while a **blank** title binds and is rejected by the command's validation.
     * Both must be a 400 that names `title` — a client cannot act on "malformed or unreadable".
     */
    @Test
    fun `create variant without a name returns 400 naming the name field`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "notitle-${randomSuffix()}"
        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "No Title"}""", baseHeaders(key)),
            String::class.java,
        )

        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug/variants",
            HttpMethod.POST,
            HttpEntity("""{"key": "english"}""", baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        // Assert on the errors[] entry, not a bare contains("title"): the ProblemDetail's own
        // "title":"Bad Request" member makes a substring check pass even when the field is unnamed.
        assertThat(JsonPath.read<List<String>>(response.body!!, "$.errors[*].field"))
            .describedAs("a 400 for a missing name must name the offending field, not just say the body is unreadable")
            .contains("name")
    }

    @Test
    fun `create variant with a blank name returns 400 naming the name field`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "blank-${randomSuffix()}"
        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Blank Title"}""", baseHeaders(key)),
            String::class.java,
        )

        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug/variants",
            HttpMethod.POST,
            HttpEntity("""{"key": "english", "name": "   "}""", baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(JsonPath.read<List<String>>(response.body!!, "$.errors[*].field")).containsExactly("name")
    }

    @Test
    fun `create variant with a wrong-typed field returns 400 naming that field`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "wrongtype-${randomSuffix()}"
        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Wrong Type"}""", baseHeaders(key)),
            String::class.java,
        )

        // attributes is Map<String,String>; a scalar cannot bind. This is a *type* failure, not a
        // missing one — it must still name the field, and must not claim the field is "required".
        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug/variants",
            HttpMethod.POST,
            HttpEntity("""{"key": "english", "name": "English", "attributes": 42}""", baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(JsonPath.read<List<String>>(response.body!!, "$.errors[*].field")).contains("attributes")
    }

    @Test
    fun `create variant with a valid name returns 201`() {
        val (tenantKey, key) = seedTenantAndKey()
        val slug = "valid-${randomSuffix()}"
        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "$slug", "name": "Valid Title"}""", baseHeaders(key)),
            String::class.java,
        )

        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug/variants",
            HttpMethod.POST,
            HttpEntity("""{"key": "english", "name": "English Invoice"}""", baseHeaders(key)),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.CREATED)
        assertThat(JsonPath.read<String>(response.body!!, "$.name")).isEqualTo("English Invoice")
    }

    @Test
    fun `list templates paginates with a page envelope and accurate totals`() {
        val (tenantKey, key) = seedTenantAndKey()
        // Seed three templates so a size=2 page splits into two pages.
        repeat(3) { i ->
            restTemplate.exchange(
                "${draft(tenantKey)}/templates",
                HttpMethod.POST,
                HttpEntity("""{"key": "page-$i-${randomSuffix()}", "name": "Page $i"}""", baseHeaders(key)),
                String::class.java,
            )
        }

        val first = restTemplate.exchange(
            "${draft(tenantKey)}/templates?page=0&size=2",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(first.statusCode).isEqualTo(HttpStatus.OK)
        val firstJson = first.body!!
        assertThat(JsonPath.read<List<Any>>(firstJson, "$.items")).hasSize(2)
        assertThat(JsonPath.read<Int>(firstJson, "$.page.number")).isEqualTo(0)
        assertThat(JsonPath.read<Int>(firstJson, "$.page.size")).isEqualTo(2)
        assertThat(JsonPath.read<Int>(firstJson, "$.page.total")).isEqualTo(3)
        assertThat(JsonPath.read<Int>(firstJson, "$.page.totalPages")).isEqualTo(2)

        val second = restTemplate.exchange(
            "${draft(tenantKey)}/templates?page=1&size=2",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        val secondJson = second.body!!
        assertThat(JsonPath.read<List<Any>>(secondJson, "$.items")).hasSize(1)
        assertThat(JsonPath.read<Int>(secondJson, "$.page.number")).isEqualTo(1)
        assertThat(JsonPath.read<Int>(secondJson, "$.page.total")).isEqualTo(3)
    }

    @Test
    fun `list templates sorts by name ascending and descending`() {
        val (tenantKey, key) = seedTenantAndKey()
        val suffix = randomSuffix()
        // Create in an order that matches neither ascending nor descending name order,
        // so the assertions prove the sort is applied rather than incidental.
        listOf("Cherry" to "cherry", "Apple" to "apple", "Banana" to "banana").forEach { (name, id) ->
            restTemplate.exchange(
                "${draft(tenantKey)}/templates",
                HttpMethod.POST,
                HttpEntity("""{"key": "$id-$suffix", "name": "$name"}""", baseHeaders(key)),
                String::class.java,
            )
        }

        val asc = restTemplate.exchange(
            "${draft(tenantKey)}/templates?sort=name&direction=asc",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(asc.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<List<String>>(asc.body!!, "$.items[*].name"))
            .containsExactly("Apple", "Banana", "Cherry")

        val desc = restTemplate.exchange(
            "${draft(tenantKey)}/templates?sort=name&direction=desc",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(desc.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<List<String>>(desc.body!!, "$.items[*].name"))
            .containsExactly("Cherry", "Banana", "Apple")
    }

    @Test
    fun `list templates name sort is case-insensitive`() {
        // Name sort uses LOWER(name), so it stays alphabetical regardless of case and
        // matches the case-insensitive search filter. Caveat: the CI Postgres collation
        // is already case-insensitive-ish, so this can't fully falsify a regression that
        // drops LOWER() — it pins intent and would catch it on a C-collation cluster.
        val (tenantKey, key) = seedTenantAndKey()
        val suffix = randomSuffix()
        listOf("banana" to "banana", "Apple" to "apple", "cherry" to "cherry").forEach { (name, id) ->
            restTemplate.exchange(
                "${draft(tenantKey)}/templates",
                HttpMethod.POST,
                HttpEntity("""{"key": "$id-$suffix", "name": "$name"}""", baseHeaders(key)),
                String::class.java,
            )
        }

        val asc = restTemplate.exchange(
            "${draft(tenantKey)}/templates?sort=name&direction=asc",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(asc.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<List<String>>(asc.body!!, "$.items[*].name"))
            .containsExactly("Apple", "banana", "cherry")
    }

    @Test
    fun `list templates sort field is matched case-insensitively, like direction`() {
        val (tenantKey, key) = seedTenantAndKey()
        val suffix = randomSuffix()
        listOf("Cherry" to "cherry", "Apple" to "apple", "Banana" to "banana").forEach { (name, id) ->
            restTemplate.exchange(
                "${draft(tenantKey)}/templates",
                HttpMethod.POST,
                HttpEntity("""{"key": "$id-$suffix", "name": "$name"}""", baseHeaders(key)),
                String::class.java,
            )
        }

        // Mixed-case 'Name'/'ASC' must be honored, not silently dropped to the default order —
        // the sort field resolves case-insensitively, matching the direction parameter.
        val response = restTemplate.exchange(
            "${draft(tenantKey)}/templates?sort=Name&direction=ASC",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<List<String>>(response.body!!, "$.items[*].name"))
            .containsExactly("Apple", "Banana", "Cherry")
    }

    @Test
    fun `list templates rejects an unrecognized direction with 400`() {
        val (tenantKey, key) = seedTenantAndKey()
        val suffix = randomSuffix()
        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "only-$suffix", "name": "Only"}""", baseHeaders(key)),
            String::class.java,
        )

        // direction is validated the same way as sort: an unrecognized non-null value fails loudly
        // (400) rather than being silently reinterpreted as the contract default. The problem body
        // enumerates the supported directions.
        val resp = restTemplate.exchange(
            "${draft(tenantKey)}/templates?sort=name&direction=sideways",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(resp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        val problem = resp.body!!
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/validation-error")
        assertThat(JsonPath.read<Int>(problem, "$.status")).isEqualTo(400)
        assertThat(JsonPath.read<String>(problem, "$.errors[0].field")).isEqualTo("direction")
        assertThat(JsonPath.read<String>(problem, "$.value")).isEqualTo("sideways")
        assertThat(JsonPath.read<List<String>>(problem, "$.supportedValues"))
            .containsExactly("asc", "desc")
    }

    @Test
    fun `list templates sorts by created and updated as distinct columns`() {
        val (tenantKey, key) = seedTenantAndKey()
        val suffix = randomSuffix()
        // Creation order (== created_at ascending) is deliberately different from both
        // name order and id order, so a correct created_at sort matches none of the other
        // columns — proving it isn't silently using name or the dt.id tiebreaker.
        //   creation:  mango,  apple,  zebra   (ids c-,  a-,  b-)
        //   name asc:  apple,  mango,  zebra
        //   id asc:    apple,  zebra,  mango
        listOf(
            "Mango" to "c-mango",
            "Apple" to "a-apple",
            "Zebra" to "b-zebra",
        ).forEach { (name, id) ->
            restTemplate.exchange(
                "${draft(tenantKey)}/templates",
                HttpMethod.POST,
                HttpEntity("""{"key": "$id-$suffix", "name": "$name"}""", baseHeaders(key)),
                String::class.java,
            )
        }
        // Bump the second-created row so updated order diverges from created order too.
        val patch = restTemplate.exchange(
            "${draft(tenantKey)}/templates/a-apple-$suffix",
            HttpMethod.PATCH,
            HttpEntity("""{"name": "Apple Updated"}""", baseHeaders(key)),
            String::class.java,
        )
        assertThat(patch.statusCode).isEqualTo(HttpStatus.OK)

        val byCreated = restTemplate.exchange(
            "${draft(tenantKey)}/templates?sort=createdAt&direction=asc",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        // Pure creation order — differs from both name-asc and id-asc above.
        assertThat(JsonPath.read<List<String>>(byCreated.body!!, "$.items[*].key"))
            .containsExactly("c-mango-$suffix", "a-apple-$suffix", "b-zebra-$suffix")

        val byUpdated = restTemplate.exchange(
            "${draft(tenantKey)}/templates?sort=lastModified&direction=asc",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        // 'apple' was updated most recently, so ascending updated_at puts it last —
        // an order created_at could never produce, proving the two columns are distinct.
        assertThat(JsonPath.read<List<String>>(byUpdated.body!!, "$.items[*].key"))
            .containsExactly("c-mango-$suffix", "b-zebra-$suffix", "a-apple-$suffix")
    }

    @Test
    fun `list templates keeps a stable order across pages when the sort key ties`() {
        val (tenantKey, key) = seedTenantAndKey()
        val suffix = randomSuffix()
        // Five templates sharing one name: the sort key ties on every row, so only the
        // dt.id tiebreaker keeps paging from repeating or dropping rows across requests.
        val ids = (0..4).map { "same-$it-$suffix" }
        ids.forEach { id ->
            restTemplate.exchange(
                "${draft(tenantKey)}/templates",
                HttpMethod.POST,
                HttpEntity("""{"key": "$id", "name": "Same Name"}""", baseHeaders(key)),
                String::class.java,
            )
        }

        val paged = (0..2).flatMap { page ->
            val resp = restTemplate.exchange(
                "${draft(tenantKey)}/templates?sort=name&direction=asc&page=$page&size=2",
                HttpMethod.GET,
                HttpEntity<String>(null, baseHeaders(key)),
                String::class.java,
            )
            JsonPath.read<List<String>>(resp.body!!, "$.items[*].key")
        }

        // Every id appears exactly once, in the id-ascending order the tiebreaker guarantees.
        // Caveat: this is a stronger assertion than CI can fully falsify — on a 5-row table
        // Postgres seq-scans in a stable heap order, so dropping the `dt.id` tiebreaker may
        // not actually reorder these pages here. The test documents and pins the intended
        // contract; the guarantee itself rests on the explicit ORDER BY tiebreaker.
        assertThat(paged).containsExactlyElementsOf(ids)
    }

    @Test
    fun `list templates with no sort parameters uses the default updated-descending order`() {
        val (tenantKey, key) = seedTenantAndKey()
        val suffix = randomSuffix()
        listOf("first", "second", "third").forEach { id ->
            restTemplate.exchange(
                "${draft(tenantKey)}/templates",
                HttpMethod.POST,
                HttpEntity("""{"key": "$id-$suffix", "name": "Template $id"}""", baseHeaders(key)),
                String::class.java,
            )
        }
        // Bump 'first' so newest-updated order differs from insertion order — otherwise
        // the assertion couldn't tell a real sort from incidental ordering.
        restTemplate.exchange(
            "${draft(tenantKey)}/templates/first-$suffix",
            HttpMethod.PATCH,
            HttpEntity("""{"name": "First Updated"}""", baseHeaders(key)),
            String::class.java,
        )

        // No sort/direction query params at all: the contract defaults (updated, desc) apply.
        val resp = restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
        // Newest-updated first: 'first' (just patched), then third, then second.
        assertThat(JsonPath.read<List<String>>(resp.body!!, "$.items[*].key"))
            .containsExactly("first-$suffix", "third-$suffix", "second-$suffix")
    }

    @Test
    fun `list templates rejects an unrecognized sort key with 400`() {
        // The contract declares sort as a free-form string with no validation of its own, so the
        // server validates it: a non-null value that isn't a supported key is rejected with a 400
        // problem+json whose body enumerates the supported keys the contract no longer advertises.
        val (tenantKey, key) = seedTenantAndKey()
        val suffix = randomSuffix()
        restTemplate.exchange(
            "${draft(tenantKey)}/templates",
            HttpMethod.POST,
            HttpEntity("""{"key": "only-$suffix", "name": "Only"}""", baseHeaders(key)),
            String::class.java,
        )

        val resp = restTemplate.exchange(
            "${draft(tenantKey)}/templates?sort=title",
            HttpMethod.GET,
            HttpEntity<String>(null, baseHeaders(key)),
            String::class.java,
        )
        assertThat(resp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        val problem = resp.body!!
        assertThat(JsonPath.read<String>(problem, "$.type")).isEqualTo("https://epistola.app/errors/validation-error")
        assertThat(JsonPath.read<Int>(problem, "$.status")).isEqualTo(400)
        assertThat(JsonPath.read<String>(problem, "$.errors[0].field")).isEqualTo("sort")
        assertThat(JsonPath.read<String>(problem, "$.value")).isEqualTo("title")
        assertThat(JsonPath.read<List<String>>(problem, "$.supportedValues"))
            .containsExactly("name", "createdAt", "lastModified")
    }

    private fun baseHeaders(apiKey: String): HttpHeaders = HttpHeaders().apply {
        contentType = MediaType.parseMediaType("application/vnd.epistola.v2+json")
        accept = listOf(MediaType.parseMediaType("application/vnd.epistola.v2+json"))
        set(HttpHeaders.USER_AGENT, "epistola-contract/0.5.0 template-it")
        set("X-EP-Node-Id", "test-node-${UUID.randomUUID()}")
        set("Authorization", "ApiKey $apiKey")
    }

    private fun seedTenantAndKey(): Pair<TenantKey, String> = withMediator {
        val tenantKey = TenantKey.of("tmpl-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenantKey, "Template Tenant")
        val created = createApiKey(tenantKey, "tmpl-it")
        tenantKey to created.plaintextKey
    }

    /** Tenant + a viewer-only key (can read but not create/edit templates). */
    private fun seedTenantAndViewerKey(): Pair<TenantKey, String> = withMediator {
        val tenantKey = TenantKey.of("tmpl-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenantKey, "Template Tenant")
        val created = createApiKey(tenantKey, "tmpl-it-viewer", roles = setOf(TenantRole.CONTENT_VIEWER))
        tenantKey to created.plaintextKey
    }

    private fun randomSuffix(): String = UUID.randomUUID().toString().take(8)

    /** The default catalog's open draft (or [catalogKey]'s): where every write goes. */
    private fun draft(tenantKey: TenantKey, catalogKey: String = CatalogKey.DEFAULT.value): String = withMediator { CatalogApiPaths.version(tenantKey, catalogKey) }

    /** The default catalog's own address, without a version. */
    private fun catalog(tenantKey: TenantKey): String = withMediator { CatalogApiPaths.catalog(tenantKey) }

    /** Marks the template ready and releases the default catalog's draft: what generation and validation read. */
    private fun markReadyAndRelease(tenantKey: TenantKey, key: String, slug: String) {
        val ready = restTemplate.exchange(
            "${draft(tenantKey)}/templates/$slug/mark-ready",
            HttpMethod.POST,
            HttpEntity<Void>(baseHeaders(key)),
            String::class.java,
        )
        assertThat(ready.statusCode).`as`(ready.body).isEqualTo(HttpStatus.OK)
        val released = restTemplate.exchange(
            "${draft(tenantKey)}/release",
            HttpMethod.POST,
            HttpEntity("{}", baseHeaders(key)),
            String::class.java,
        )
        assertThat(released.statusCode).`as`(released.body).isEqualTo(HttpStatus.OK)
    }

    private fun validTemplateModel(nodeId: String, text: String): String = """
        {
          "modelVersion": 1,
          "root": "root",
          "nodes": {
            "root": {"id": "root", "type": "root", "slots": ["root-slot"]},
            "$nodeId": {
              "id": "$nodeId",
              "type": "text",
              "slots": [],
              "props": {
                "content": {
                  "type": "doc",
                  "content": [{"type": "paragraph", "content": [{"type": "text", "text": "$text"}]}]
                }
              }
            }
          },
          "slots": {
            "root-slot": {"id": "root-slot", "nodeId": "root", "name": "children", "children": ["$nodeId"]}
          },
          "themeRef": {"type": "inherit"}
        }
    """.trimIndent()
}
