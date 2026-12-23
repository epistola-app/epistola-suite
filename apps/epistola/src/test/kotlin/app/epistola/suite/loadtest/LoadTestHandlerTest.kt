// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.loadtest

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.EnvironmentId
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.environments.commands.CreateEnvironment
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.tenants.Tenant
import app.epistola.suite.testing.TEST_TENANT_ROLES_HEADER
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.default
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

class LoadTestHandlerTest : BaseIntegrationTest() {
    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    /**
     * Sets the template's data contract with the given data examples.
     */
    private fun insertDraftContractWithExamples(tenantKey: String, templateKey: String, dataExamplesJson: String) {
        val examples = objectMapper.readValue(dataExamplesJson, Array<DataExample>::class.java).toList()
        withMediator {
            UpdateDataContract(
                templateId = TemplateId(TemplateKey.of(templateKey), CatalogId.default(TenantId(TenantKey.of(tenantKey)))),
                dataExamples = examples,
                catalogVersion = null,
            ).execute()
        }
    }

    @Nested
    inner class NewForm {
        @Test
        fun `GET new returns form with template dropdown`() = fixture {
            lateinit var testTenant: Tenant

            given {
                testTenant = tenant("Test Tenant")
            }

            whenever {
                restTemplate.getForEntity(
                    "/tenants/${testTenant.id}/load-tests/new",
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("New load test")
                assertThat(response.body).contains("Select a template")
                // Empty state: disabled dropdowns
                assertThat(response.body).contains("Select a template first")
            }
        }
    }

    @Nested
    inner class Permissions {
        @Test
        fun `starting a load test is offered and allowed only with DIAGNOSTICS_MANAGE`() = fixture {
            lateinit var testTenant: Tenant

            given {
                testTenant = tenant("Load Test Permissions Tenant")
            }

            whenever {
                // A generator used to start load tests; they are an operational tool now (ADR 0048).
                val generator = HttpHeaders().apply { set(TEST_TENANT_ROLES_HEADER, "CONTENT_VIEWER,DOCUMENT_GENERATOR") }
                val administrator = HttpHeaders().apply { set(TEST_TENANT_ROLES_HEADER, "TENANT_ADMINISTRATOR") }
                listOf(
                    restTemplate.exchange("/tenants/${testTenant.id}/load-tests", HttpMethod.GET, HttpEntity<Void>(administrator), String::class.java),
                    restTemplate.exchange("/tenants/${testTenant.id}/load-tests/new", HttpMethod.GET, HttpEntity<Void>(generator), String::class.java),
                    restTemplate.exchange("/tenants/${testTenant.id}/load-tests", HttpMethod.GET, HttpEntity<Void>(HttpHeaders()), String::class.java),
                )
            }

            then {
                val (administratorList, generatorForm, fullList) = result<List<org.springframework.http.ResponseEntity<String>>>()
                assertThat(administratorList.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(administratorList.body).contains("/load-tests/new")
                assertThat(generatorForm.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
                assertThat(fullList.body).contains("/load-tests/new")
            }
        }
    }

    @Nested
    inner class HtmxTemplateOptions {
        @Test
        fun `GET new (HTMX) without templateId returns empty-state fragment`() = fixture {
            lateinit var testTenant: Tenant

            given {
                testTenant = tenant("Test Tenant")
            }

            whenever {
                val headers = HttpHeaders()
                headers.set("HX-Request", "true")
                val request = HttpEntity<Void>(headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/load-tests/new",
                    HttpMethod.GET,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("Select a template first")
                assertThat(response.body).doesNotContain("versionId")
            }
        }

        @Test
        fun `GET new (HTMX) with invalid templateId returns empty-state fragment`() = fixture {
            lateinit var testTenant: Tenant

            given {
                testTenant = tenant("Test Tenant")
            }

            whenever {
                val headers = HttpHeaders()
                headers.set("HX-Request", "true")
                val request = HttpEntity<Void>(headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/load-tests/new?templateId=",
                    HttpMethod.GET,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).contains("Select a template first")
            }
        }

        @Test
        fun `GET new (HTMX) with valid templateId returns variant and environment dropdowns, defaulting to the latest release`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var templateId: String

            given {
                testTenant = tenant("Test Tenant")
                val template = template(testTenant, "Invoice Template")
                val tenantId = TenantId(testTenant.id)
                val tplId = TemplateId(template.id, CatalogId.default(tenantId))
                templateId = "default/${template.id.value}"
                val envKey = TestIdHelpers.nextEnvironmentId()
                CreateEnvironment(id = EnvironmentId(envKey, tenantId), name = "Production").execute()
            }

            whenever {
                val headers = HttpHeaders()
                headers.set("HX-Request", "true")
                headers.set("HX-Trigger-Name", "templateId")
                val request = HttpEntity<Void>(headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/load-tests/new?templateId=$templateId",
                    HttpMethod.GET,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                // Should contain variant dropdown with the default (initial) variant selected
                assertThat(response.body).contains("variantId")
                assertThat(response.body).contains("initial")
                // A run renders a release, never a template version, so there is no version choice.
                assertThat(response.body).doesNotContain("versionId")
                // The environment chooses the release; without one, the latest release is rendered.
                assertThat(response.body).contains("environmentId")
                assertThat(response.body).contains("Production")
                assertThat(response.body).contains("None: the latest release")
            }
        }

        @Test
        fun `GET new (HTMX) keeps the chosen environment when the variant changes`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var templateId: String
            lateinit var defaultVariantKey: String

            given {
                testTenant = tenant("Test Tenant")
                val template = template(testTenant, "Invoice Template")
                val tenantId = TenantId(testTenant.id)
                val tplId = TemplateId(template.id, CatalogId.default(tenantId))
                templateId = "default/${template.id.value}"
                defaultVariantKey = VariantKey.INITIAL.value
                val defaultVariantId = VariantKey.of(defaultVariantKey)
                CreateEnvironment(id = EnvironmentId(EnvironmentKey.of("production"), tenantId), name = "Production").execute()
            }

            whenever {
                val headers = HttpHeaders()
                headers.set("HX-Request", "true")
                headers.set("HX-Trigger-Name", "variantId")
                val request = HttpEntity<Void>(headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/load-tests/new" +
                        "?templateId=$templateId&variantId=$defaultVariantKey&environmentId=production",
                    HttpMethod.GET,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                assertThat(response.body).containsPattern("value=\"production\"\\s+selected")
            }
        }

        @Test
        fun `GET new (HTMX) with variant change selects that variant`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var templateId: String
            lateinit var customVariantId: String

            given {
                testTenant = tenant("Test Tenant")
                val template = template(testTenant, "Invoice Template")
                val tenantId = TenantId(testTenant.id)
                val tplId = TemplateId(template.id, CatalogId.default(tenantId))
                templateId = "default/${template.id.value}"
                val customVariant = variant(testTenant, template, title = "Dutch")
                customVariantId = customVariant.id.value
            }

            whenever {
                val headers = HttpHeaders()
                headers.set("HX-Request", "true")
                headers.set("HX-Trigger-Name", "variantId")
                val request = HttpEntity<Void>(headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/load-tests/new" +
                        "?templateId=$templateId&variantId=$customVariantId",
                    HttpMethod.GET,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                // Should contain Dutch variant selected
                assertThat(response.body).contains("Dutch")
                assertThat(response.body).containsPattern("value=\"$customVariantId\"\\s+selected")
            }
        }

        @Test
        fun `GET new (HTMX) with templateId and exampleId returns pre-filled JSON`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var templateId: String
            lateinit var exampleId: String

            given {
                testTenant = tenant("Test Tenant")
                val template = template(testTenant, "Invoice Template")
                templateId = "default/${template.id.value}"

                // Add data examples via contract version
                val exampleData = objectMapper.createObjectNode().put("title", "Test Invoice")
                // An example is addressed by its key (ADR 0033).
                val example = DataExample(id = "example-1", name = "Sample Invoice", data = exampleData, key = "example-1")
                exampleId = example.id
                insertDraftContractWithExamples(
                    testTenant.id.value,
                    template.id.value,
                    objectMapper.writeValueAsString(listOf(example)),
                )
            }

            whenever {
                val headers = HttpHeaders()
                headers.set("HX-Request", "true")
                headers.set("HX-Trigger-Name", "exampleId")
                val request = HttpEntity<Void>(headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/load-tests/new" +
                        "?templateId=$templateId&exampleId=$exampleId&variantId=default",
                    HttpMethod.GET,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                // Should contain the pre-filled JSON from the example
                assertThat(response.body).contains("Test Invoice")
                // Should contain the example dropdown with selection
                assertThat(response.body).contains("Sample Invoice")
                // Variant should be preserved
                assertThat(response.body).contains("variantId")
            }
        }

        @Test
        fun `GET new (HTMX) pre-fills an example as it is sent, a data type's example taken in`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var templateId: String

            given {
                testTenant = tenant("Test Tenant")
                val template = template(testTenant, "Invoice Template")
                templateId = "default/${template.id.value}"
                withMediator {
                    val catalog = CatalogId.default(TenantId(testTenant.id))
                    CreateDataType(
                        DataTypeId(DataTypeKey.of("person"), catalog),
                        "Person",
                        schema = mapOf("type" to "object", "properties" to mapOf("name" to mapOf("type" to "string"))),
                        dataExamples = listOf(DataTypeExampleEntry("ada", "Ada", mapOf("name" to "Ada Lovelace"))),
                        catalogVersion = null,
                    ).execute()
                    UpdateDataContract(
                        templateId = TemplateId(TemplateKey.of(template.id.value), catalog),
                        dataModel = objectMapper.readValue("""{"type":"object","properties":{"to":{"${'$'}ref":"epistola:dataType/person"}}}""", ObjectNode::class.java),
                        dataExamples = listOf(
                            DataExample(id = "example-1", name = "Sample", key = "example-1", data = objectMapper.readValue("""{"to":{"${'$'}epistolaExample":"epistola:dataType/person#ada"}}""", ObjectNode::class.java)),
                        ),
                        catalogVersion = null,
                    ).execute()
                }
            }

            whenever {
                val headers = HttpHeaders()
                headers.set("HX-Request", "true")
                headers.set("HX-Trigger-Name", "exampleId")
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/load-tests/new?templateId=$templateId&exampleId=example-1&variantId=default",
                    HttpMethod.GET,
                    HttpEntity<Void>(headers),
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.body).contains("Ada Lovelace").doesNotContain("epistolaExample")
            }
        }

        @Test
        fun `POST (HTMX) with invalid form returns shaped 422 with OOB global form error`() = fixture {
            lateinit var testTenant: Tenant

            given {
                testTenant = tenant("Test Tenant")
            }

            whenever {
                val headers = HttpHeaders()
                headers.set("HX-Request", "true")
                headers.contentType = org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED
                val request = HttpEntity("targetCount=100", headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/load-tests",
                    HttpMethod.POST,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                // Shaped error contract (see HtmxDsl.globalFormError): real error
                // status + HX-Reswap (the client opt-in marker) + an OOB fragment
                // replacing the form's global error slot.
                assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
                assertThat(response.headers.getFirst("HX-Reswap")).isEqualTo("none")
                assertThat(response.body).contains("hx-swap-oob")
                assertThat(response.body).contains("start-load-test-error")
                assertThat(response.body).contains("is required")
            }
        }

        @Test
        fun `POST (non-HTMX) with invalid form re-renders the page with the error in the slot`() = fixture {
            lateinit var testTenant: Tenant

            given {
                testTenant = tenant("Test Tenant")
            }

            whenever {
                val headers = HttpHeaders()
                headers.contentType = org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED
                val request = HttpEntity("targetCount=100", headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/load-tests",
                    HttpMethod.POST,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
                // Full page render: the standardized `error` model key lights up
                // the form's slot (epistola-web/form-error fragment).
                assertThat(response.body).contains("start-load-test-error")
                assertThat(response.body).contains("form-global-error")
                assertThat(response.body).contains("is required")
            }
        }

        @Test
        fun `GET new (HTMX) with template without examples shows manual JSON entry`() = fixture {
            lateinit var testTenant: Tenant
            lateinit var templateId: String

            given {
                testTenant = tenant("Test Tenant")
                val template = template(testTenant, "Empty Template")
                templateId = "default/${template.id.value}"
            }

            whenever {
                val headers = HttpHeaders()
                headers.set("HX-Request", "true")
                headers.set("HX-Trigger-Name", "templateId")
                val request = HttpEntity<Void>(headers)
                restTemplate.exchange(
                    "/tenants/${testTenant.id}/load-tests/new?templateId=$templateId",
                    HttpMethod.GET,
                    request,
                    String::class.java,
                )
            }

            then {
                val response = result<org.springframework.http.ResponseEntity<String>>()
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
                // Should contain manual entry hint
                assertThat(response.body).contains("Enter JSON test data manually")
                // Should NOT contain example selector
                assertThat(response.body).doesNotContain("Data example")
                // The environment choice is offered whatever the data examples are
                assertThat(response.body).contains("environmentId")
            }
        }
    }
}
