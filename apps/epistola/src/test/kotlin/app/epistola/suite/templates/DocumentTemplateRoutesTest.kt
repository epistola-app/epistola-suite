// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates

import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.catalog.commands.CreateCatalog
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
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.UpdateDocumentTemplate
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.queries.ListDocumentTemplates
import app.epistola.suite.templates.queries.ListDocumentTemplatesHandler
import app.epistola.suite.templates.queries.variants.GetVariant
import app.epistola.suite.tenants.Tenant
import app.epistola.suite.testing.TEST_TENANT_ROLES_HEADER
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.default
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.themes.commands.CreateTheme
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.util.LinkedMultiValueMap
import tools.jackson.databind.ObjectMapper

class DocumentTemplateRoutesTest : BaseIntegrationTest() {
    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Autowired
    private lateinit var listDocumentTemplatesHandler: ListDocumentTemplatesHandler

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    /**
     * Sets the template's data contract through the command, as an author would. `forceUpdate`
     * because some tests seed examples that do not satisfy the schema on purpose; an empty
     * example list keeps the examples the template has, or gives it an empty one.
     */
    private fun insertDraftContract(
        tenantKey: String,
        templateKey: String,
        dataModel: String? = null,
        dataExamples: String = "[]",
    ) {
        val examples = objectMapper.readValue(dataExamples, Array<DataExample>::class.java).toList()
        withMediator {
            val templateId = TemplateId(TemplateKey.of(templateKey), CatalogId.default(TenantId(TenantKey.of(tenantKey))))
            // A contract needs an example; a test that gives none gets an empty one.
            val current = GetDataContract(templateId, catalogVersion = null).query()?.dataExamples.orEmpty()
            UpdateDataContract(
                templateId = templateId,
                dataModel = dataModel?.let { objectMapper.readValue(it, tools.jackson.databind.node.ObjectNode::class.java) },
                dataExamples = examples.ifEmpty { current.ifEmpty { listOf(DataExample("example-1", "Example 1", objectMapper.createObjectNode())) } },
                forceUpdate = true,
                catalogVersion = null,
            ).execute()
        }
    }

    private fun createDraftContractWithExample(tenant: Tenant, template: DocumentTemplate) = withMediator {
        val templateId = TemplateId(template.id, CatalogId.default(TenantId(tenant.id)))
        UpdateDataContract(
            templateId = templateId,
            dataExamples = listOf(
                DataExample(
                    id = "example-1",
                    key = "example-1",
                    name = "Example 1",
                    data = objectMapper.createObjectNode(),
                ),
            ),
            catalogVersion = null,
        ).execute()
    }

    private fun pdfPageCount(pdfBytes: ByteArray): Int = Regex("""/Type\s*/Page\b""")
        .findAll(pdfBytes.toString(Charsets.ISO_8859_1))
        .count()

    @Test
    fun `GET templates returns list page with template data`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            template(testTenant, "Invoice Template")
            template(testTenant, "Contract Template")
            template(testTenant, "Letter Template")
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("<title>Templates - Epistola</title>")
            assertThat(response.body).contains("Invoice Template")
            assertThat(response.body).contains("Contract Template")
            assertThat(response.body).contains("Letter Template")
        }
    }

    @Test
    fun `GET templates returns empty table when no templates exist`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("<title>Templates - Epistola</title>")
            assertThat(response.body).doesNotContain("Invoice Template")
        }
    }

    @Test
    fun `GET templates with empty catalog filter shows catalog-specific empty state not onboarding`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            // Tenant has a template (in the default catalog), so it is not a
            // first-run tenant; filtering to an empty catalog must not claim it is.
            template(testTenant, "Invoice Template")
            withMediator { CreateCatalog(tenantKey = testTenant.id, id = CatalogKey.of("marketing"), name = "Marketing").execute() }
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/marketing/templates", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            val body = response.body!!
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(body).contains("No templates in this catalog")
            assertThat(body).doesNotContain("No templates yet")
            assertThat(body).doesNotContain("Create your first document template")
        }
    }

    @Test
    fun `GET templates search filters by name`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            template(testTenant, "Invoice Template")
            template(testTenant, "Contract Template")
            template(testTenant, "Letter Template")
        }

        whenever {
            val headers = HttpHeaders()
            headers.set("HX-Request", "true")
            val request = HttpEntity<Void>(headers)
            restTemplate.exchange(
                "/tenants/${testTenant.id}/templates/search?q=Invoice",
                org.springframework.http.HttpMethod.GET,
                request,
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("Invoice Template")
            assertThat(response.body).doesNotContain("Contract Template")
            assertThat(response.body).doesNotContain("Letter Template")
        }
    }

    @Test
    fun `GET templates wires the search box to the live sort state`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            template(testTenant, "Apple")
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates?sort=name&dir=asc", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            val body = response.body!!
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            // The search box (in the page header, outside the swapped table)
            // includes [data-search-param] elements, so searching after a sort
            // doesn't silently revert to the page-load sort.
            assertThat(body).contains("hx-include=\"[data-search-param]\"")
            // The swapped fragment carries the current sort/dir, each tagged
            // data-search-param (selector + 2 hidden inputs = 3 occurrences).
            assertThat(body).contains("name=\"sort\" value=\"name\"")
            assertThat(body).contains("name=\"dir\" value=\"asc\"")
            assertThat(body.split("data-search-param").size - 1).isGreaterThanOrEqualTo(3)
        }
    }

    @Test
    fun `GET templates search with empty query returns all templates`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            template(testTenant, "Invoice Template")
            template(testTenant, "Contract Template")
            template(testTenant, "Letter Template")
        }

        whenever {
            val headers = HttpHeaders()
            headers.set("HX-Request", "true")
            val request = HttpEntity<Void>(headers)
            restTemplate.exchange(
                "/tenants/${testTenant.id}/templates/search",
                org.springframework.http.HttpMethod.GET,
                request,
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("Invoice Template")
            assertThat(response.body).contains("Contract Template")
            assertThat(response.body).contains("Letter Template")
        }
    }

    private fun rowCount(body: String): Int = body.split("data-testid=\"template-row\"").size - 1

    @Test
    fun `GET templates paginates at 10 rows per page`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            repeat(25) { i -> template(testTenant, "Template %02d".format(i)) }
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(rowCount(response.body!!)).isEqualTo(10)
            assertThat(response.body).contains("Page 1 of 3")
            assertThat(response.body).contains("data-testid=\"template-pagination\"")
            assertThat(response.body).contains("data-testid=\"pagination-next\"")
            // First page has no Previous link, only the disabled placeholder.
            assertThat(response.body).doesNotContain("data-testid=\"pagination-prev\"")
            assertThat(response.body).contains("data-testid=\"sort-name\"")
        }
    }

    @Test
    fun `GET templates last page returns the remaining rows`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            repeat(25) { i -> template(testTenant, "Template %02d".format(i)) }
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates?page=3", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(rowCount(response.body!!)).isEqualTo(5)
            assertThat(response.body).contains("Page 3 of 3")
        }
    }

    @Test
    fun `GET templates with an overflowing page does not 500`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            repeat(25) { i -> template(testTenant, "Template %02d".format(i)) }
        }

        whenever {
            // (page - 1) * PAGE_SIZE would overflow Int to a negative OFFSET if
            // the page were not capped; must clamp to the last page, not 500.
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates?page=2147483647", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(rowCount(response.body!!)).isEqualTo(5)
            assertThat(response.body).contains("Page 3 of 3")
        }
    }

    @Test
    fun `GET templates clamps an out-of-range page to the last page`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            repeat(25) { i -> template(testTenant, "Template %02d".format(i)) }
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates?page=99", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            // Page 99 overshoots; the windowed count recovers the real total and
            // the request is clamped to the last page (3) with its 5 rows.
            assertThat(rowCount(response.body!!)).isEqualTo(5)
            assertThat(response.body).contains("Page 3 of 3")
        }
    }

    @Test
    fun `GET templates search sorts by name ascending`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            template(testTenant, "Banana")
            template(testTenant, "Apple")
            template(testTenant, "Cherry")
        }

        whenever {
            val headers = HttpHeaders()
            headers.set("HX-Request", "true")
            val request = HttpEntity<Void>(headers)
            restTemplate.exchange(
                "/tenants/${testTenant.id}/templates/search?sort=name&dir=asc",
                HttpMethod.GET,
                request,
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            val body = response.body!!
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(body.indexOf("Apple")).isLessThan(body.indexOf("Banana"))
            assertThat(body.indexOf("Banana")).isLessThan(body.indexOf("Cherry"))
            // All 4 sortable columns always carry exactly one chevron (no layout
            // shift); the active column (name, asc) is the only up-chevron.
            assertThat(body.split("ep-sort-icon").size - 1).isEqualTo(3)
            assertThat(body.split("icon-chevron-up").size - 1).isEqualTo(1)
        }
    }

    @Test
    fun `GET templates search sorts by name descending`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            template(testTenant, "Banana")
            template(testTenant, "Apple")
            template(testTenant, "Cherry")
        }

        whenever {
            val headers = HttpHeaders()
            headers.set("HX-Request", "true")
            val request = HttpEntity<Void>(headers)
            restTemplate.exchange(
                "/tenants/${testTenant.id}/templates/search?sort=name&dir=desc",
                HttpMethod.GET,
                request,
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            val body = response.body!!
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(body.indexOf("Cherry")).isLessThan(body.indexOf("Banana"))
            assertThat(body.indexOf("Banana")).isLessThan(body.indexOf("Apple"))
            // All 4 sortable columns always carry exactly one chevron (no layout
            // shift); sorting descending means none point up.
            assertThat(body.split("ep-sort-icon").size - 1).isEqualTo(3)
            assertThat(body).doesNotContain("icon-chevron-up")
        }
    }

    @Test
    fun `GET templates sort headers honor each column's default direction`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            template(testTenant, "Apple")
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            val body = response.body!!
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            // A first click on an inactive column uses its TemplateSort.defaultDescending:
            // Variants/Last Modified are naturally descending, Name/Catalog ascending.
            assertThat(body).contains("sort=variants&amp;dir=desc")
            assertThat(body).contains("sort=name&amp;dir=asc")
        }
    }

    @Test
    fun `GET templates with invalid sort param falls back to updated`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            template(testTenant, "Apple")
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates?sort=not-a-column", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            val body = response.body!!
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            // An unknown sort resolves to UPDATED descending: only the active
            // column carries a non-none aria-sort, and its header toggles to asc.
            assertThat(body).contains("aria-sort=\"descending\"")
            assertThat(body).contains("sort=updated&amp;dir=asc")
        }
    }

    @Test
    fun `GET templates sorts by variant count descending`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            val many = template(testTenant, "ManyVariants")
            val some = template(testTenant, "SomeVariants")
            template(testTenant, "FewVariants")
            repeat(2) { variant(testTenant, many) }
            variant(testTenant, some)
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates?sort=variants&dir=desc", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            val body = response.body!!
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(body.indexOf("ManyVariants")).isLessThan(body.indexOf("SomeVariants"))
            assertThat(body.indexOf("SomeVariants")).isLessThan(body.indexOf("FewVariants"))
        }
    }

    @Test
    fun `GET templates sorts by last modified descending`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            template(testTenant, "OldestTemplate")
            template(testTenant, "MiddleTemplate")
            val newest = template(testTenant, "ToBeTouched")
            // Re-touch in a strictly later transaction so its updated_at (NOW())
            // is newest regardless of creation-time tie resolution.
            withMediator {
                UpdateDocumentTemplate(
                    id = TemplateId(newest.id, testCatalog(TenantId(testTenant.id), CatalogKey.of("default"))),
                    name = "RecentlyTouched",
                    catalogVersion = null,
                ).execute()
            }
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates?sort=updated&dir=desc", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            val body = response.body!!
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(body.indexOf("RecentlyTouched")).isLessThan(body.indexOf("OldestTemplate"))
            assertThat(body.indexOf("RecentlyTouched")).isLessThan(body.indexOf("MiddleTemplate"))
        }
    }

    @Test
    fun `GET templates paginates within an active catalog filter`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
            val tenantId = TenantId(testTenant.id)
            template(testTenant, "Default Catalog Only")
            withMediator {
                CreateCatalog(tenantKey = testTenant.id, id = CatalogKey.of("marketing"), name = "Marketing").execute()
                repeat(12) { i ->
                    CreateDocumentTemplate(
                        id = TemplateId(TemplateKey.of("mkt-%02d".format(i)), testCatalog(tenantId, CatalogKey.of("marketing"))),
                        name = "Marketing %02d".format(i),
                        catalogVersion = null,
                    ).execute()
                }
            }
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/marketing/templates?page=2", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            val body = response.body!!
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            // 12 marketing templates → 2 pages; page 2 holds the remaining 2, the
            // default-catalog template is excluded, and the filter rides the links.
            assertThat(body).contains("Page 2 of 2")
            assertThat(rowCount(body)).isEqualTo(2)
            assertThat(body).doesNotContain("Default Catalog Only")
            assertThat(body).contains("/catalogs/${testTenant.id}/marketing/templates")
        }
    }

    @Test
    fun `POST templates creates new template`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
        }

        whenever {
            val headers = HttpHeaders()
            headers.contentType = MediaType.APPLICATION_FORM_URLENCODED
            val formData = LinkedMultiValueMap<String, String>()
            formData.add("slug", "new-template")
            formData.add("name", "New Template")
            formData.add("catalog", "default")
            val request = HttpEntity(formData, headers)
            restTemplate.postForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates", request, String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("New Template")

            val templates = listDocumentTemplatesHandler.handle(
                ListDocumentTemplates(tenantId = TenantId(testTenant.id), searchTerm = "New Template", catalogVersion = null),
            )
            assertThat(templates).hasSize(1)
        }
    }

    @Test
    fun `POST templates redirects to the new template's data contract on success`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
        }

        whenever {
            val headers = HttpHeaders()
            headers.contentType = MediaType.APPLICATION_FORM_URLENCODED
            val formData = LinkedMultiValueMap<String, String>()
            formData.add("slug", "htmx-template")
            formData.add("name", "HTMX Template")
            formData.add("catalog", "default")
            val request = HttpEntity(formData, headers)
            restTemplate.postForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates", request, String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            // TestHttpClient follows the 303 redirect to the template's Data contract tab
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("HTMX Template").contains("data-testid=\"contract-start\"")

            val templates = listDocumentTemplatesHandler.handle(
                ListDocumentTemplates(tenantId = TenantId(testTenant.id), searchTerm = "HTMX Template", catalogVersion = null),
            )
            assertThat(templates).hasSize(1)
        }
    }

    @Test
    fun `POST templates with empty name returns validation error`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
        }

        whenever {
            val headers = HttpHeaders()
            headers.contentType = MediaType.APPLICATION_FORM_URLENCODED
            headers.set("HX-Request", "true")
            val formData = LinkedMultiValueMap<String, String>()
            formData.add("slug", "valid-slug")
            formData.add("name", "")
            formData.add("catalog", "default")
            val request = HttpEntity(formData, headers)
            restTemplate.postForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates", request, String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            // Dialog contract: field errors re-render the form in place (retargeted
            // to the form, not the list) with a 422.
            assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(response.headers.getFirst("HX-Retarget")).isEqualTo("#create-template-form")
            assertThat(response.headers.getFirst("HX-Reswap")).isEqualTo("outerHTML")
            assertThat(response.body).contains("Name is required")
            assertThat(response.body).contains("form-error")

            val templates = listDocumentTemplatesHandler.handle(ListDocumentTemplates(tenantId = TenantId(testTenant.id), catalogVersion = null))
            assertThat(templates).isEmpty()
        }
    }

    @Test
    fun `POST templates with blank name returns validation error`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
        }

        whenever {
            val headers = HttpHeaders()
            headers.contentType = MediaType.APPLICATION_FORM_URLENCODED
            headers.set("HX-Request", "true")
            val formData = LinkedMultiValueMap<String, String>()
            formData.add("slug", "valid-slug")
            formData.add("name", "   ")
            formData.add("catalog", "default")
            val request = HttpEntity(formData, headers)
            restTemplate.postForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates", request, String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(response.headers.getFirst("HX-Retarget")).isEqualTo("#create-template-form")
            assertThat(response.body).contains("Name is required")

            val templates = listDocumentTemplatesHandler.handle(ListDocumentTemplates(tenantId = TenantId(testTenant.id), catalogVersion = null))
            assertThat(templates).isEmpty()
        }
    }

    @Test
    fun `POST templates with name exceeding 100 characters returns validation error`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
        }

        whenever {
            val headers = HttpHeaders()
            headers.contentType = MediaType.APPLICATION_FORM_URLENCODED
            headers.set("HX-Request", "true")
            val formData = LinkedMultiValueMap<String, String>()
            formData.add("slug", "valid-slug")
            formData.add("name", "a".repeat(101))
            formData.add("catalog", "default")
            val request = HttpEntity(formData, headers)
            restTemplate.postForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates", request, String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(response.headers.getFirst("HX-Retarget")).isEqualTo("#create-template-form")
            assertThat(response.body).contains("Name must be 100 characters or less")

            val templates = listDocumentTemplatesHandler.handle(ListDocumentTemplates(tenantId = TenantId(testTenant.id), catalogVersion = null))
            assertThat(templates).isEmpty()
        }
    }

    @Test
    fun `POST templates validation error preserves form value`() = fixture {
        lateinit var testTenant: Tenant

        given {
            testTenant = tenant("Test Tenant")
        }

        whenever {
            val headers = HttpHeaders()
            headers.contentType = MediaType.APPLICATION_FORM_URLENCODED
            headers.set("HX-Request", "true")
            val formData = LinkedMultiValueMap<String, String>()
            formData.add("name", "a".repeat(256))
            formData.add("catalog", "default")
            val request = HttpEntity(formData, headers)
            restTemplate.postForEntity("/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates", request, String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(response.headers.getFirst("HX-Retarget")).isEqualTo("#create-template-form")
            // The form should contain the submitted value (trimmed but preserved)
            assertThat(response.body).contains("value=\"${"a".repeat(256)}\"")
        }
    }

    @Nested
    inner class ValidateSchemaEndpointTest {

        @Test
        fun `POST validate-schema is refused without TEMPLATE_EDIT`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                headers.set(TEST_TENANT_ROLES_HEADER, "CONTENT_VIEWER")
                val body = """{"schema": {"type": "object", "properties": {"name": {"type": "string"}}}}"""
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/validate-schema",
                    HttpEntity(body, headers),
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
            }
        }

        @Test
        fun `POST validate-schema returns compatible when no examples exist`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val body = """{"schema": {"type": "object", "properties": {"name": {"type": "string"}}}}"""
                val request = HttpEntity(body, headers)
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/validate-schema",
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("\"compatible\":true")
                assertThat(response.body).contains("\"migrations\":[]")
                assertThat(response.body).contains("\"errors\":[]")
            }
        }

        @Test
        fun `POST validate-schema returns compatible when examples match schema`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                // Add data model and example via contract version
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataModel = """{"type": "object", "properties": {"name": {"type": "string"}}}""",
                    dataExamples = objectMapper.writeValueAsString(
                        listOf(
                            DataExample(
                                id = "1",
                                name = "Example 1",
                                data = objectMapper.valueToTree(mapOf("name" to "John")),
                            ),
                        ),
                    ),
                )
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val body = """{"schema": {"type": "object", "properties": {"name": {"type": "string"}}}}"""
                val request = HttpEntity(body, headers)
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/validate-schema",
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("\"compatible\":true")
            }
        }

        @Test
        fun `POST validate-schema judges formats as the template says, unless the request says otherwise`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            val draft7 = """{"${'$'}schema": "http://json-schema.org/draft-07/schema#", "type": "object", "properties": {"email": {"type": "string", "format": "email"}}}"""

            given {
                testTenant = tenant("Validate Formats Tenant")
                template = template(testTenant, "Validate Formats Template")
                withMediator {
                    UpdateDataContract(
                        templateId = TemplateId(template.id, CatalogId.default(TenantId(testTenant.id))),
                        dataModel = objectMapper.readValue(draft7, tools.jackson.databind.node.ObjectNode::class.java),
                        dataExamples = listOf(DataExample("example-1", "Example 1", objectMapper.valueToTree(mapOf("email" to "hello")))),
                        checkFormats = false,
                        catalogVersion = null,
                    ).execute()
                }
            }

            whenever {
                val headers = HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }
                val url = "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/validate-schema"
                listOf("""{"schema": $draft7}""", """{"schema": $draft7, "checkFormats": true}""")
                    .map { restTemplate.postForEntity(url, HttpEntity(it, headers), String::class.java) }
            }

            then {
                val (stored, on) = result<List<org.springframework.http.ResponseEntity<String>>>()
                // The template checks no formats, so draft 7's email is a note.
                assertThat(stored.body).contains("\"compatible\":true")
                assertThat(on.body).contains("\"compatible\":false")
            }
        }

        @Test
        fun `POST validate-schema returns migrations for type mismatch`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                // Add a data example with a number where string is expected via contract version
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataExamples = objectMapper.writeValueAsString(
                        listOf(
                            DataExample(
                                id = "1",
                                name = "Example 1",
                                data = objectMapper.valueToTree(mapOf("count" to 42)),
                            ),
                        ),
                    ),
                )
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                // Schema expects string but example has number
                val body = """{"schema": {"type": "object", "properties": {"count": {"type": "string"}}}}"""
                val request = HttpEntity(body, headers)
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/validate-schema",
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("\"compatible\":false")
                assertThat(response.body).contains("\"autoMigratable\":true")
                // Stored by its key, derived from its name (ADR 0033).
                assertThat(response.body).contains("\"exampleId\":\"example-1\"")
            }
        }

        @Test
        fun `POST validate-schema returns 404 for non-existent template`() = fixture {
            lateinit var testTenant: Tenant
            val nonExistentTemplateId = "non-existent-template"

            given {
                testTenant = tenant("Test Tenant")
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val body = """{"schema": {"type": "object", "properties": {"name": {"type": "string"}}}}"""
                val request = HttpEntity(body, headers)
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/$nonExistentTemplateId/validate-schema",
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
            }
        }

        @Test
        fun `POST validate-schema uses provided examples instead of stored ones`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                // Add a stored data example that matches the schema via contract version
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataExamples = objectMapper.writeValueAsString(
                        listOf(
                            DataExample(
                                id = "stored",
                                name = "Stored Example",
                                data = objectMapper.valueToTree(mapOf("name" to "John")),
                            ),
                        ),
                    ),
                )
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                // Provide different examples in the request that have type mismatch
                val body = """{
                    "schema": {"type": "object", "properties": {"name": {"type": "string"}}},
                    "examples": [{"id": "provided", "name": "Provided Example", "data": {"name": 123}}]
                }"""
                val request = HttpEntity(body, headers)
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/validate-schema",
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("\"compatible\":false")
                assertThat(response.body).contains("\"exampleId\":\"provided\"")
                assertThat(response.body).doesNotContain("\"exampleId\":\"stored\"")
            }
        }
    }

    @Nested
    inner class DataExampleEndpointsTest {

        @Test
        fun `PATCH data-example updates a single example`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                // Add initial data examples via contract version
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataExamples = objectMapper.writeValueAsString(
                        listOf(
                            DataExample(
                                id = "example-1",
                                key = "example-1",
                                name = "Example 1",
                                data = objectMapper.valueToTree(mapOf("name" to "John")),
                            ),
                            DataExample(
                                id = "example-2",
                                name = "Example 2",
                                data = objectMapper.valueToTree(mapOf("name" to "Jane")),
                            ),
                        ),
                    ),
                )
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val body = """{"name": "Updated Example", "data": {"name": "Updated John"}}"""
                val request = HttpEntity(body, headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/data-examples/example-1",
                    HttpMethod.PATCH,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("\"id\":\"example-1\"")
                assertThat(response.body).contains("\"name\":\"Updated Example\"")
                assertThat(response.body).contains("Updated John")

                // Verify the other example is unchanged via contract version
                val contract = mediator.query(GetDataContract(templateId = TemplateId(template.id, CatalogId.default(TenantId(testTenant.id))), catalogVersion = null))
                assertThat(contract).isNotNull
                assertThat(contract!!.dataExamples).hasSize(2)
                assertThat(contract.dataExamples.find { it.id == "example-2" }?.name).isEqualTo("Example 2")
            }
        }

        @Test
        fun `PATCH data-example with partial update only updates provided fields`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataExamples = objectMapper.writeValueAsString(
                        listOf(
                            DataExample(
                                id = "example-1",
                                key = "example-1",
                                name = "Original Name",
                                data = objectMapper.valueToTree(mapOf("field" to "original")),
                            ),
                        ),
                    ),
                )
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                // Only update name, not data
                val body = """{"name": "New Name"}"""
                val request = HttpEntity(body, headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/data-examples/example-1",
                    HttpMethod.PATCH,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("\"name\":\"New Name\"")
                assertThat(response.body).contains("original") // Data unchanged
            }
        }

        @Test
        fun `PATCH data-example returns 404 for non-existent example`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val body = """{"name": "Updated"}"""
                val request = HttpEntity(body, headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/data-examples/non-existent",
                    HttpMethod.PATCH,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
            }
        }

        @Test
        fun `PATCH data-example returns 404 for non-existent template`() = fixture {
            lateinit var testTenant: Tenant
            val nonExistentTemplateId = "non-existent-template"

            given {
                testTenant = tenant("Test Tenant")
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val body = """{"name": "Updated"}"""
                val request = HttpEntity(body, headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/$nonExistentTemplateId/data-examples/example-1",
                    HttpMethod.PATCH,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
            }
        }

        @Test
        fun `PATCH data-example validates against schema`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                // Add schema and example via contract version
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataModel = """{"type": "object", "properties": {"count": {"type": "integer"}}}""",
                    dataExamples = objectMapper.writeValueAsString(
                        listOf(
                            DataExample(
                                id = "example-1",
                                key = "example-1",
                                name = "Example 1",
                                data = objectMapper.valueToTree(mapOf("count" to 42)),
                            ),
                        ),
                    ),
                )
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                // Invalid: count should be integer but sending string
                val body = """{"data": {"count": "not-a-number"}}"""
                val request = HttpEntity(body, headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/data-examples/example-1",
                    HttpMethod.PATCH,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                assertThat(response.body).contains("errors")
            }
        }

        @Test
        fun `PATCH data-example with forceUpdate saves despite validation errors`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataModel = """{"type": "object", "properties": {"count": {"type": "integer"}}}""",
                    dataExamples = objectMapper.writeValueAsString(
                        listOf(
                            DataExample(
                                id = "example-1",
                                key = "example-1",
                                name = "Example 1",
                                data = objectMapper.valueToTree(mapOf("count" to 42)),
                            ),
                        ),
                    ),
                )
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val body = """{"data": {"count": "not-a-number"}, "forceUpdate": true}"""
                val request = HttpEntity(body, headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/data-examples/example-1",
                    HttpMethod.PATCH,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("warnings")
                assertThat(response.body).contains("not-a-number")
            }
        }

        @Test
        fun `DELETE data-example removes a single example`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataExamples = objectMapper.writeValueAsString(
                        listOf(
                            DataExample(
                                id = "example-1",
                                key = "example-1",
                                name = "Example 1",
                                data = objectMapper.valueToTree(mapOf("name" to "John")),
                            ),
                            DataExample(
                                id = "example-2",
                                name = "Example 2",
                                data = objectMapper.valueToTree(mapOf("name" to "Jane")),
                            ),
                        ),
                    ),
                )
            }

            whenever {
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/data-examples/example-1",
                    HttpMethod.DELETE,
                    null,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.NO_CONTENT)

                // Verify example-1 is gone, example-2 remains
                val contract = mediator.query(GetDataContract(templateId = TemplateId(template.id, CatalogId.default(TenantId(testTenant.id))), catalogVersion = null))
                assertThat(contract).isNotNull
                assertThat(contract!!.dataExamples).hasSize(1)
                assertThat(contract.dataExamples[0].id).isEqualTo("example-2")
            }
        }

        @Test
        fun `DELETE data-example rejects removing the last example`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataExamples = objectMapper.writeValueAsString(
                        listOf(
                            DataExample(
                                id = "example-1",
                                key = "example-1",
                                name = "Example 1",
                                data = objectMapper.createObjectNode(),
                            ),
                        ),
                    ),
                )
            }

            whenever {
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/data-examples/example-1",
                    HttpMethod.DELETE,
                    null,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                assertThat(response.headers.contentType).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON)
                assertThat(response.body).contains("/data-example-required")
                assertThat(response.body).contains("At least one data example is required")

                val contract = mediator.query(
                    GetDataContract(
                        templateId = TemplateId(template.id, CatalogId.default(TenantId(testTenant.id))),
                        catalogVersion = null,
                    ),
                )
                assertThat(contract!!.dataExamples).hasSize(1)
            }
        }

        @Test
        fun `DELETE data-example returns 404 for non-existent example`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataExamples = objectMapper.writeValueAsString(
                        listOf(
                            DataExample(
                                id = "example-1",
                                key = "example-1",
                                name = "Example 1",
                                data = objectMapper.valueToTree(mapOf("name" to "John")),
                            ),
                        ),
                    ),
                )
            }

            whenever {
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/data-examples/non-existent",
                    HttpMethod.DELETE,
                    null,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
            }
        }

        @Test
        fun `DELETE data-example returns 404 for non-existent template`() = fixture {
            lateinit var testTenant: Tenant
            val nonExistentTemplateId = "non-existent-template"

            given {
                testTenant = tenant("Test Tenant")
            }

            whenever {
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/$nonExistentTemplateId/data-examples/example-1",
                    HttpMethod.DELETE,
                    null,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
            }
        }
    }

    @Nested
    inner class DataContractPageTest {

        @Test
        fun `GET data contract edit mode renders the sticky save controls host`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Data Contract Edit Tenant")
                template = template(testTenant, "Data Contract Edit Template")
                createDraftContractWithExample(testTenant, template)
            }

            whenever {
                restTemplate.getForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/data-contract?edit=true",
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("class=\"contract-status-bar\"")
                assertThat(response.body).contains("id=\"contract-save-controls\"")
                assertThat(response.body).contains("Done editing")
            }
        }

        @Test
        fun `GET data contract view mode offers Edit and no publishing or history`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Data Contract View Tenant")
                template = template(testTenant, "Data Contract View Template")
                createDraftContractWithExample(testTenant, template)
            }

            whenever {
                restTemplate.getForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/data-contract",
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                // The status bar's Edit opens the contract editor.
                assertThat(response.body).contains("/templates/${template.id}/data-contract?edit=true")
                assertThat(response.body).doesNotContain("contract/publish")
                assertThat(response.body).doesNotContain("History")
                assertThat(response.body).doesNotContain("id=\"contract-save-controls\"")
            }
        }

        @Test
        fun `PATCH contract updates the schema and examples in place`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Contract Patch Tenant")
                template = template(testTenant, "Contract Patch Template")
            }

            whenever {
                val headers = HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }
                val body = """{"dataModel": {"type": "object", "properties": {"name": {"type": "string"}}},
                    "dataExamples": [{"id": "ex-1", "name": "Example", "data": {"name": "Ada"}}]}"""
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/contract",
                    HttpMethod.PATCH,
                    HttpEntity(body, headers),
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("\"success\":true")
                val contract = mediator.query(GetDataContract(TemplateId(template.id, CatalogId.default(TenantId(testTenant.id))), catalogVersion = null))!!
                assertThat(contract.dataModel?.get("properties")?.has("name")).isTrue()
                // Stored by its key, derived from its name (ADR 0033): its id from now on.
                assertThat(contract.dataExamples.map { it.id }).containsExactly("example")
            }
        }

        @Test
        fun `POST contract compatibility measures the next schema against the base release`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            val headers = HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }
            val tags = """{"type": "object", "properties": {"tags": {"type": "array", "items": {"type": "string"}}}}"""
            val unique = """{"type": "object", "properties": {"tags": {"type": "array", "items": {"type": "string"}, "uniqueItems": true}}}"""

            given {
                testTenant = tenant("Contract Check Tenant")
                template = template(testTenant, "Contract Check Template")
                insertDraftContract(tenantKey = testTenant.id.value, templateKey = template.id.value, dataModel = tags)
                withMediator { mediator.releaseNext(CatalogId.default(TenantId(testTenant.id))) }
                // The draft already makes the tags unique since release 1.0.0.
                insertDraftContract(tenantKey = testTenant.id.value, templateKey = template.id.value, dataModel = unique)
            }

            whenever {
                val url = "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/contract/compatibility"
                val patterned = """{"next": {"type": "object", "properties": {"tags": {"type": "array", "items": {"type": "string", "pattern": "^[a-z]+$"}, "uniqueItems": true}}}}"""
                val wider = """{"next": {"type": "object", "properties": {"tags": {"type": "array", "items": {"type": "string"}}, "note": {"type": "string"}}}}"""
                listOf(patterned, wider).map { restTemplate.postForEntity(url, HttpEntity(it, headers), String::class.java) }
            }

            then {
                val (breaking, wider) = result<List<org.springframework.http.ResponseEntity<String>>>()
                assertThat(breaking.statusCode).isEqualTo(HttpStatus.OK)
                val body = objectMapper.readTree(breaking.body)
                assertThat(body["base"].asString()).isEqualTo("1.0.0")
                val changes = body["breakingChanges"].associateBy { it["description"].asString() }
                assertThat(changes.keys).containsExactlyInAnyOrder("\"tags\" must now hold unique items", "each item of \"tags\" must now match ^[a-z]+$")
                val saved = changes.getValue("\"tags\" must now hold unique items")
                assertThat(saved["type"].asString()).isEqualTo("CONSTRAINT_NARROWED")
                assertThat(saved["path"].asString()).isEqualTo("tags")
                assertThat(saved["certain"].asBoolean()).isTrue()
                assertThat(saved["alreadySaved"].asBoolean()).isTrue()
                val added = changes.getValue("each item of \"tags\" must now match ^[a-z]+$")
                assertThat(added["certain"].asBoolean()).isFalse()
                assertThat(added["alreadySaved"].asBoolean()).isFalse()
                assertThat(wider.body).isEqualTo("""{"base":"1.0.0","breakingChanges":[]}""")
            }
        }

        @Test
        fun `PATCH contract stores whether formats are checked, and the editor page passes it on`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            val headers = HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }

            given {
                testTenant = tenant("Contract Formats Tenant")
                template = template(testTenant, "Contract Formats Template")
            }

            whenever {
                val base = "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}"
                val before = restTemplate.getForEntity("$base/data-contract?edit=true", String::class.java)
                // A draft 7 contract checks formats on its own; off, an address that is none is accepted.
                val body = """{"dataModel": {"${'$'}schema": "http://json-schema.org/draft-07/schema#", "type": "object", "properties": {"email": {"type": "string", "format": "email"}}},
                    "dataExamples": [{"id": "ex-1", "name": "Example", "data": {"email": "hello"}}], "checkFormats": false}"""
                val saved = restTemplate.exchange("$base/contract", HttpMethod.PATCH, HttpEntity(body, headers), String::class.java)
                listOf(before, saved, restTemplate.getForEntity("$base/data-contract?edit=true", String::class.java))
            }

            then {
                val (before, saved, after) = result<List<org.springframework.http.ResponseEntity<String>>>()
                assertThat(before.body).`as`("no setting yet").doesNotContain("data-check-formats")
                assertThat(saved.statusCode).isEqualTo(HttpStatus.OK)
                val contract = mediator.query(GetDataContract(TemplateId(template.id, CatalogId.default(TenantId(testTenant.id))), catalogVersion = null))!!
                assertThat(contract.checkFormats).isFalse()
                assertThat(after.body).contains("data-check-formats=\"false\"")
            }
        }

        @Test
        fun `POST contract compatibility warns that checking formats breaks the base release`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            val headers = HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }
            val email = """{"${'$'}schema": "https://json-schema.org/draft/2020-12/schema", "type": "object", "properties": {"email": {"type": "string", "format": "email"}}}"""

            given {
                testTenant = tenant("Contract Formats Check Tenant")
                template = template(testTenant, "Contract Formats Check Template")
                insertDraftContract(tenantKey = testTenant.id.value, templateKey = template.id.value, dataModel = email)
                withMediator { mediator.releaseNext(CatalogId.default(TenantId(testTenant.id))) }
            }

            whenever {
                val url = "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/contract/compatibility"
                listOf("true", "false").map { restTemplate.postForEntity(url, HttpEntity("""{"next": $email, "checkFormats": $it}""", headers), String::class.java) }
            }

            then {
                val (on, off) = result<List<org.springframework.http.ResponseEntity<String>>>()
                val changes = objectMapper.readTree(on.body)["breakingChanges"].toList().map { it["description"].asString() }
                assertThat(changes).containsExactly("its data contract's formats are checked now, which rejects values that do not match them")
                assertThat(off.body).isEqualTo("""{"base":"1.0.0","breakingChanges":[]}""")
            }
        }

        @Test
        fun `PATCH contract refuses examples that break the schema unless forced, then warns`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            val headers = HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }
            val body = { force: Boolean ->
                """{"dataModel": {"type": "object", "properties": {"age": {"type": "integer"}}},
                    "dataExamples": [{"id": "ex-1", "name": "Example", "data": {"age": "old"}}], "forceUpdate": $force}"""
            }

            given {
                testTenant = tenant("Contract Force Tenant")
                template = template(testTenant, "Contract Force Template")
            }

            whenever {
                val url = "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/contract"
                restTemplate.exchange(url, HttpMethod.PATCH, HttpEntity(body(false), headers), String::class.java) to
                    restTemplate.exchange(url, HttpMethod.PATCH, HttpEntity(body(true), headers), String::class.java)
            }

            then {
                val (refused, forced) = result<Pair<org.springframework.http.ResponseEntity<String>, org.springframework.http.ResponseEntity<String>>>()
                assertThat(refused.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                assertThat(refused.body).contains("Example data does not match the schema")
                assertThat(forced.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(forced.body).contains("\"warnings\"")
            }
        }

        @Test
        fun `PATCH contract with a pattern that is not a regular expression names the field`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Contract Pattern Tenant")
                template = template(testTenant, "Contract Pattern Template")
            }

            whenever {
                val headers = HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }
                val body = """{"dataModel": {"type": "object", "properties": {"name": {"type": "string", "pattern": "(["}}}}"""
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/contract",
                    HttpMethod.PATCH,
                    HttpEntity(body, headers),
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                // What the editor's status bar shows: the field, in words, not Java's exception.
                assertThat(response.body)
                    .contains("Property \\\"\$.name\\\" has a \\\"pattern\\\" that is not a regular expression: Unclosed character class")
                    .doesNotContain("PatternSyntaxException")
            }
        }
    }

    @Nested
    inner class EditorPageAndAssetsTest {

        @Test
        fun `GET editor page renders and references template editor bundle`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                variantId = variant(testTenant, template, "Default").id
            }

            whenever {
                restTemplate.getForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/editor",
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("id=\"editor-container\"")
                assertThat(response.body).contains("/editor/template-editor-")
                assertThat(response.body).contains("\"features\": {")
                assertThat(response.body).contains("\"aiChat\":{\"enabled\":false")
                assertThat(response.body).contains("\"badge\":{\"label\":\"Alpha\",\"className\":\"badge-alpha\"}")
                // The walkthrough is off in the test profile (application-test.yaml), so the
                // flag the editor gets follows the configuration; its default is KnownFeaturesTest's.
                assertThat(response.body).contains("\"editorWalkthrough\":{\"enabled\":false")
                assertThat(response.body).contains("\"moduleUrl\": \"/editor/ai-plugin-")
                assertThat(response.body).contains("\"moduleUrl\": \"/editor/walkthrough-plugin-")
                assertThat(response.body).contains("\"stylesheetUrl\": \"/editor/ai-plugin-")
                assertThat(response.body).doesNotContain("<link rel=\"stylesheet\" href=\"/editor/ai-plugin-")
            }
        }

        /**
         * Documents name a catalog by its key, which is also how an image or stencil that names no
         * catalog resolves its own; catalog lists name it by address. Given the address as its key,
         * the editor looked the catalog's own images up under an alias that does not exist.
         */
        @Test
        fun `GET editor page names its catalog by key for documents and by address for lists`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Editor Catalog Tenant")
                template = template(testTenant, "Editor Catalog Template")
                variantId = variant(testTenant, template, "Default").id
            }

            whenever {
                restTemplate.getForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/editor",
                    String::class.java,
                )
            }

            then {
                val body = result<org.springframework.http.ResponseEntity<String>>().body!!
                assertThat(body).contains("\"catalogId\": \"default\"")
                assertThat(body).contains("\"catalogAddress\": \"${testTenant.id}/default\"")
            }
        }

        @Test
        fun `GET editor page includes effective theme defaults`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Themed Editor Tenant")
                template = template(testTenant, "Themed Editor Template")
                variantId = variant(testTenant, template, "Default").id
                withMediator {
                    val catalogId = CatalogId.default(TenantId(testTenant.id))
                    val themeId = ThemeId(ThemeKey.of("editor-theme"), catalogId)
                    CreateTheme(
                        id = themeId,
                        name = "Editor Theme",
                        documentStyles = mapOf("fontSize" to "10pt"),
                        spacingUnit = 6f,
                        catalogVersion = null,
                    ).execute()
                    UpdateDocumentTemplate(
                        id = TemplateId(template.id, catalogId),
                        themeId = themeId.key,
                        themeCatalog = testCatalog(TemplateId(template.id, catalogId).tenantKey, themeId.catalogKey),
                        catalogVersion = null,
                    ).execute()
                }
            }

            whenever {
                restTemplate.getForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/editor",
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("\"theme\": {")
                assertThat(response.body).contains("\"documentStyles\":{\"fontSize\":\"10pt\"}")
                assertThat(response.body).contains("\"spacingUnit\":6.0")
            }
        }

        @Test
        fun `GET editor page includes AI assets when ai chat is enabled`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("AI Editor Tenant")
                template = template(testTenant, "AI Editor Template")
                variantId = variant(testTenant, template, "Default").id
                SaveFeatureToggle(testTenant.id, KnownFeatures.AI_CHAT, enabled = true).execute()
            }

            whenever {
                restTemplate.getForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/editor",
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("\"moduleUrl\": \"/editor/ai-plugin-")
                assertThat(response.body).contains("\"stylesheetUrl\": \"/editor/ai-plugin-")
                assertThat(response.body).doesNotContain("<link rel=\"stylesheet\" href=\"/editor/ai-plugin-")
                assertThat(response.body).contains("\"features\": {")
                assertThat(response.body).contains("\"aiChat\":{\"enabled\":true")
                assertThat(response.body).contains("\"badge\":{\"label\":\"Alpha\",\"className\":\"badge-alpha\"}")
            }
        }

        @Test
        fun `GET template editor asset is served in test profile`() = fixture {
            whenever {
                restTemplate.getForEntity("/editor/template-editor.js", String::class.java)
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).isNotBlank
                assertThat(response.body).contains("mountEditor")
            }
        }

        @Test
        fun `GET walkthrough plugin asset is served in test profile`() = fixture {
            whenever {
                restTemplate.getForEntity("/editor/walkthrough-plugin.js", String::class.java)
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).isNotBlank
                assertThat(response.body).contains("createEditorPlugin")
            }
        }
    }

    @Nested
    inner class PreviewEndpointTest {

        @Test
        fun `POST preview for a variant that is gone says so in a sentence`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/gone/preview",
                    HttpEntity("""{"data": {}}""", headers),
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
                assertThat(response.body).contains("could not be found").contains("Reload the page")
            }
        }

        @Test
        fun `POST preview returns 400 with structured errors when data validation fails`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                // Create a variant (which also creates a draft)
                val createdVariant = variant(testTenant, template, "Default")
                variantId = createdVariant.id
                // Add schema that requires 'name' field via contract version
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataModel = """{"type": "object", "properties": {"name": {"type": "string"}}, "required": ["name"]}""",
                )
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                // Send data without required 'name' field
                val body = """{"data": {}}"""
                val request = HttpEntity(body, headers)
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/preview",
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                assertThat(response.headers.contentType?.includes(MediaType.APPLICATION_JSON)).isTrue()
                assertThat(response.body).contains("errors")
                assertThat(response.body).contains("name")
            }
        }

        @Test
        fun `POST preview refuses a request body larger than a preview needs`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                variantId = variant(testTenant, template, "Default").id
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                // Past the 8 MB a preview's data and live model need (EPIS-2026-009).
                val body = """{"data": {"blob": "${"x".repeat(9 * 1024 * 1024)}"}}"""
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/preview",
                    HttpEntity(body, headers),
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.CONTENT_TOO_LARGE)
            }
        }

        @Test
        fun `POST preview tells the author which expression is refused for what it would cost`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                variantId = variant(testTenant, template, "Default").id
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val condition = "\$pad('x', 500)"
                val body = """
                    {"data": {}, "templateModel": {
                      "modelVersion": 1, "root": "root",
                      "nodes": {
                        "root": {"id": "root", "type": "root", "slots": ["s"]},
                        "c": {"id": "c", "type": "conditional", "slots": [], "props": {"condition": {"raw": "$condition"}}}
                      },
                      "slots": {"s": {"id": "s", "nodeId": "root", "name": "children", "children": ["c"]}}
                    }}
                """.trimIndent()
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/preview",
                    HttpEntity(body, headers),
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                assertThat(response.body).contains("errors").contains("\$pad('x', 500)").contains("100")
            }
        }

        @Test
        fun `POST preview returns 400 with structured errors when data type is wrong`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                val createdVariant = variant(testTenant, template, "Default")
                variantId = createdVariant.id
                // Add schema that expects 'count' to be integer via contract version
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataModel = """{"type": "object", "properties": {"count": {"type": "integer"}}}""",
                )
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                // Send string instead of integer
                val body = """{"data": {"count": "not-a-number"}}"""
                val request = HttpEntity(body, headers)
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/preview",
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                assertThat(response.headers.contentType?.includes(MediaType.APPLICATION_JSON)).isTrue()
                assertThat(response.body).contains("errors")
            }
        }

        @Test
        fun `POST preview identifies the component and preserves the validation code`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                variantId = variant(testTenant, template, "Default").id
            }

            whenever {
                val templateModel = mapOf(
                    "modelVersion" to 1,
                    "root" to "root",
                    "nodes" to mapOf(
                        "root" to mapOf(
                            "id" to "root",
                            "type" to "root",
                            "slots" to listOf("root-slot"),
                        ),
                        "stencil-component" to mapOf(
                            "id" to "stencil-component",
                            "type" to "stencil",
                            "slots" to emptyList<String>(),
                            "props" to mapOf(
                                "stencilKey" to "address-block",
                                "version" to 2,
                                "draftVersion" to 2,
                                "parameterSchemaSnapshot" to mapOf(
                                    "type" to "object",
                                    "properties" to mapOf(
                                        "param1" to mapOf("type" to "string"),
                                    ),
                                    "required" to listOf("param1"),
                                ),
                            ),
                        ),
                    ),
                    "slots" to mapOf(
                        "root-slot" to mapOf(
                            "id" to "root-slot",
                            "nodeId" to "root",
                            "name" to "children",
                            "children" to listOf("stencil-component"),
                        ),
                    ),
                )
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val request = HttpEntity(
                    objectMapper.writeValueAsString(
                        mapOf(
                            "templateModel" to templateModel,
                            "data" to emptyMap<String, Any?>(),
                        ),
                    ),
                    headers,
                )
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/preview",
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                val error = objectMapper.readTree(response.body).path("errors").path(0)
                assertThat(error.get("path").stringValue())
                    .isEqualTo(
                        "templateModel.nodes.stencil-component.props.parameterBindings.param1",
                    )
                assertThat(error.get("message").stringValue())
                    .contains("Stencil 'address-block'")
                    .contains("component 'stencil-component'")
                    .contains("parameter 'param1'")
                assertThat(error.get("code").stringValue())
                    .isEqualTo("NODE_PARAMETER_BINDING_MISSING_REQUIRED")
            }
        }

        @Test
        fun `POST preview returns 404 for non-existent variant`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            val nonExistentVariantId = "non-existent-variant"

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val body = """{"data": {}}"""
                val request = HttpEntity(body, headers)
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$nonExistentVariantId/preview",
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
            }
        }

        @Test
        fun `POST preview returns 404 for non-existent template`() = fixture {
            lateinit var testTenant: Tenant
            val nonExistentTemplateId = "non-existent-template"
            val nonExistentVariantId = "non-existent-variant"

            given {
                testTenant = tenant("Test Tenant")
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val body = """{"data": {}}"""
                val request = HttpEntity(body, headers)
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/$nonExistentTemplateId/variants/$nonExistentVariantId/preview",
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
            }
        }

        @Test
        fun `POST preview returns PDF when data is valid`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                val createdVariant = variant(testTenant, template, "Default")
                variantId = createdVariant.id
                // Add schema that requires 'name' field via contract version
                insertDraftContract(
                    tenantKey = testTenant.id.value,
                    templateKey = template.id.value,
                    dataModel = """{"type": "object", "properties": {"name": {"type": "string"}}, "required": ["name"]}""",
                )
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                // Send valid data with required 'name' field and a minimal template model
                // The templateModel is required because the draft is created without one
                val body = """{
                    "data": {"name": "John Doe"},
                    "templateModel": {
                        "modelVersion": 1,
                        "root": "root-1",
                        "nodes": {
                            "root-1": {"id": "root-1", "type": "root", "slots": ["slot-1"]}
                        },
                        "slots": {
                            "slot-1": {"id": "slot-1", "nodeId": "root-1", "name": "children", "children": []}
                        },
                        "themeRef": {"type": "inherit"}
                    }
                }"""
                val request = HttpEntity(body, headers)
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/preview",
                    request,
                    ByteArray::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<ByteArray>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.headers.contentType).isEqualTo(MediaType.APPLICATION_PDF)
            }
        }

        @Test
        fun `POST preview with a character the font cannot draw says which character and where`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                variantId = variant(testTenant, template, "Default").id
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                // A new template renders as PDF/A, and the built-in font has no emoji.
                val body = """{
                    "data": {},
                    "templateModel": {
                        "modelVersion": 1,
                        "root": "root-1",
                        "nodes": {
                            "root-1": {"id": "root-1", "type": "root", "slots": ["slot-1"]},
                            "greeting": {"id": "greeting", "type": "text", "props": {"content": {"type": "doc", "content": [
                                {"type": "paragraph", "content": [{"type": "text", "text": "Thank you 😀"}]}
                            ]}}}
                        },
                        "slots": {
                            "slot-1": {"id": "slot-1", "nodeId": "root-1", "name": "children", "children": ["greeting"]}
                        },
                        "themeRef": {"type": "inherit"}
                    }
                }"""
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/preview",
                    HttpEntity(body, headers),
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                assertThat(response.body).contains("U+1F600 (GRINNING FACE)").contains("text block greeting")
            }
        }

        @Test
        fun `POST live preview uses the spacing unit of the theme as it is now`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Preview Spacing Tenant")
                template = template(testTenant, "Preview Spacing Template")
                variantId = variant(testTenant, template, "Default").id
            }

            whenever {
                fun preview(): ByteArray {
                    val headers = HttpHeaders()
                    headers.contentType = MediaType.APPLICATION_JSON
                    val textNodes = (1..5).joinToString(",") { index ->
                        """"text-$index": {
                            "id": "text-$index",
                            "type": "text",
                            "slots": [],
                            "styles": {"marginBottom": "10sp"},
                            "props": {"content": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text", "text": "SPACING-$index"}]}]}}
                        }"""
                    }
                    val textChildren = (1..5).joinToString(",") { index -> "\"text-$index\"" }
                    val body = """{
                        "data": {},
                        "templateModel": {
                            "modelVersion": 1,
                            "root": "root-1",
                            "nodes": {
                                "root-1": {"id": "root-1", "type": "root", "slots": ["slot-1"]},
                                $textNodes
                            },
                            "slots": {
                                "slot-1": {"id": "slot-1", "nodeId": "root-1", "name": "children", "children": [$textChildren]}
                            },
                            "themeRef": {"type": "inherit"}
                        }
                    }"""
                    return requireNotNull(
                        restTemplate.postForEntity(
                            "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/preview",
                            HttpEntity(body, headers),
                            ByteArray::class.java,
                        ).body,
                    )
                }

                val defaultPdf = preview()
                withMediator {
                    val catalogId = CatalogId.default(TenantId(testTenant.id))
                    CreateTheme(id = ThemeId(ThemeKey.of("spacious"), catalogId), name = "Spacious", spacingUnit = 20f, catalogVersion = null).execute()
                    UpdateDocumentTemplate(
                        id = TemplateId(template.id, catalogId),
                        themeId = ThemeKey.of("spacious"),
                        themeCatalog = testCatalog(testTenant.id, catalogId.key),
                        catalogVersion = null,
                    ).execute()
                }
                val largePdf = preview()
                pdfPageCount(defaultPdf) to pdfPageCount(largePdf)
            }

            then {
                val (defaultPages, largePages) = result<Pair<Int, Int>>()
                assertThat(largePages).isGreaterThan(defaultPages)
            }
        }

        @Test
        fun `POST preview returns PDF when no schema is defined`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                val createdVariant = variant(testTenant, template, "Default")
                variantId = createdVariant.id
                // No schema defined, any data should be valid
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                // Provide a minimal v2 template document since drafts are created without one
                val body = """{
                    "data": {"anything": "goes"},
                    "templateModel": {
                        "modelVersion": 1,
                        "root": "root-1",
                        "nodes": {
                            "root-1": {"id": "root-1", "type": "root", "slots": ["slot-1"]}
                        },
                        "slots": {
                            "slot-1": {"id": "slot-1", "nodeId": "root-1", "name": "children", "children": []}
                        },
                        "themeRef": {"type": "inherit"}
                    }
                }"""
                val request = HttpEntity(body, headers)
                restTemplate.postForEntity(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/preview",
                    request,
                    ByteArray::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<ByteArray>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.headers.contentType).isEqualTo(MediaType.APPLICATION_PDF)
            }
        }
    }

    @Nested
    inner class DraftSaveEndpointTest {

        /** The editor names the revision it last read or saved; a save over someone else's is refused. */
        @Test
        fun `PUT content against a stale revision is refused with resource-modified, and answers the new revision otherwise`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                variantId = variant(testTenant, template, "Default").id
            }

            then {
                val url = "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/content"
                val opened = withMediator {
                    GetVariant(VariantId(variantId!!, TemplateId(template.id, CatalogId.default(TenantId(testTenant.id)))), catalogVersion = null).query()!!.revision
                }
                fun save(text: String, revision: Long?) = restTemplate.exchange(
                    url,
                    HttpMethod.PUT,
                    HttpEntity(
                        """{"expectedRevision": ${revision ?: "null"}, "templateModel": {"modelVersion": 1, "root": "root-1",
                            "nodes": {"root-1": {"id": "root-1", "type": "root", "slots": ["slot-1"]},
                                      "t-1": {"id": "t-1", "type": "text", "slots": [], "props": {"content": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text", "text": "$text"}]}]}}}},
                            "slots": {"slot-1": {"id": "slot-1", "nodeId": "root-1", "name": "children", "children": ["t-1"]}},
                            "themeRef": {"type": "inherit"}}}""",
                        HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON },
                    ),
                    String::class.java,
                )

                val mine = save("mine", opened)
                assertThat(mine.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(mine.body).contains("\"revision\":${opened + 1}")

                val theirs = save("theirs", opened)
                assertThat(theirs.statusCode).isEqualTo(HttpStatus.PRECONDITION_FAILED)
                assertThat(theirs.body).contains("resource-modified")

                assertThat(save("overwrite", null).statusCode).`as`("without a revision the save goes through").isEqualTo(HttpStatus.OK)
            }
        }

        @Test
        fun `PUT content returns validation error message for invalid stencil parameter binding`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var template: DocumentTemplate
            var variantId: VariantKey? = null

            given {
                testTenant = tenant("Test Tenant")
                template = template(testTenant, "Test Template")
                variantId = variant(testTenant, template, "Default").id
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = MediaType.APPLICATION_JSON
                val body = """{
                    "templateModel": {
                        "modelVersion": 1,
                        "root": "root-1",
                        "nodes": {
                            "root-1": {"id": "root-1", "type": "root", "slots": ["slot-1"]},
                            "stencil-1": {
                                "id": "stencil-1",
                                "type": "stencil",
                                "slots": [],
                                "props": {
                                    "stencilKey": "letter",
                                    "version": 1,
                                    "parameterSchemaSnapshot": {
                                        "type": "object",
                                        "properties": {"param1": {"type": "string"}},
                                        "required": ["param1"]
                                    },
                                    "parameterBindings": {"param1": "'hello there' &"}
                                }
                            }
                        },
                        "slots": {
                            "slot-1": {"id": "slot-1", "nodeId": "root-1", "name": "children", "children": ["stencil-1"]}
                        },
                        "themeRef": {"type": "inherit"}
                    }
                }"""
                val request = HttpEntity(body, headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/catalogs/${testTenant.id}/default/templates/${template.id}/variants/$variantId/content",
                    HttpMethod.PUT,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                assertThat(response.headers.contentType?.includes(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
                // Machine-readable discriminator is the problem `type` URI (the
                // draft-save ValidationProblemDetail), not flattened to a generic
                // validation type nor smuggled as a message prefix.
                assertThat(response.body).contains("\"type\":\"https://epistola.app/errors/node-parameter-binding-syntax-invalid\"")
                assertThat(response.body).contains("parameter binding 'param1' expression is invalid")
                // Field path is carried structurally under errors[].
                assertThat(response.body).contains("templateModel.nodes.stencil-1.props.parameterBindings.param1")
                // The old SCREAMING_CODE: message prefix is gone.
                assertThat(response.body).doesNotContain("SYNTAX_INVALID: parameter")
                assertThat(response.body).doesNotContain("trace")
            }
        }
    }
}
