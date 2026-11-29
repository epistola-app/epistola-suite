// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.loadtest

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.environments.queries.ListEnvironments
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.form
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.htmxTriggerName
import app.epistola.suite.htmx.isHtmx
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.queryParamInt
import app.epistola.suite.htmx.redirect
import app.epistola.suite.i18n.Translator
import app.epistola.suite.loadtest.commands.CancelLoadTest
import app.epistola.suite.loadtest.commands.StartLoadTest
import app.epistola.suite.loadtest.model.LoadTestRunKey
import app.epistola.suite.loadtest.queries.GetLoadTestRequests
import app.epistola.suite.loadtest.queries.GetLoadTestRun
import app.epistola.suite.loadtest.queries.ListLoadTestRuns
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.requirePermission
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.model.DataExamples
import app.epistola.suite.templates.queries.GetDocumentTemplate
import app.epistola.suite.templates.queries.ListDocumentTemplates
import app.epistola.suite.templates.queries.variants.ListVariants
import app.epistola.suite.tenants.queries.GetTenant
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@Component
class LoadTestHandler(
    private val objectMapper: ObjectMapper,
    private val translator: Translator,
) {
    /**
     * List all load test runs for a tenant.
     */
    fun list(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val tenant = GetTenant(tenantKey).query() ?: return ServerResponse.notFound().build()
        val runs = ListLoadTestRuns(tenantId = tenantKey, limit = 50).query()

        return ServerResponse.ok().page("loadtest/list") {
            "pageTitle" to translator.t("ep.app.loadtest-handler.load-tests-epistola")
            "tenant" to tenant
            "tenantId" to tenantKey
            "runs" to runs
        }
    }

    /**
     * Show form to configure a new load test.
     *
     * Uses unified HTMX DSL pattern:
     * - Non-HTMX requests: renders the full page with template/environment dropdowns.
     * - HTMX requests: returns partial fragments for variant, environment, and data example
     *   dropdowns based on the current form selection. Uses HX-Trigger-Name to determine
     *   which field triggered the request (templateId, variantId, or exampleId).
     */
    fun newForm(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val tenantId = TenantId(tenantKey)
        // Starting a run is managing diagnostics (StartLoadTest); reading runs is not.
        requirePermission(tenantKey, Permission.DIAGNOSTICS_MANAGE)

        // Check if this is a template selection (HTMX cascade update)
        // Template select value is "namespace/catalogKey/templateKey" (ADR 0034, section 9)
        val templateIdStr = request.param("templateId").orElse("")
        val slashIdx = templateIdStr.lastIndexOf('/')
        val catalog = if (slashIdx > 0) app.epistola.suite.htmx.catalogNamed(tenantId, templateIdStr.substring(0, slashIdx)) else null
        val templateKeyStr = if (slashIdx > 0) templateIdStr.substring(slashIdx + 1) else templateIdStr
        val templateKey = TemplateKey.validateOrNull(templateKeyStr)

        // If no template selected, return empty fragment for HTMX or full page for non-HTMX
        if (templateKey == null) {
            return request.htmx {
                onFullPage {
                    page("loadtest/new") {
                        "pageTitle" to translator.t("ep.app.loadtest-handler.start-load-test-epistola")
                        "tenantId" to tenantKey
                        "templates" to ListDocumentTemplates(tenantId = tenantId, catalogVersion = null).query()
                        "environments" to ListEnvironments(tenantId = tenantId).query()
                    }
                }
                fragment("loadtest/new", "template-options-empty")
            }
        }

        val templateId = TemplateId(templateKey, catalog ?: return ServerResponse.badRequest().build())

        // Template selected - prepare cascade data
        val variants = ListVariants(templateId = templateId, catalogVersion = null).query()
        val dataContract = GetDataContract(templateId = templateId, catalogVersion = null).query()
        val dataExamples = dataContract?.dataExamples ?: DataExamples.EMPTY
        val environments = ListEnvironments(tenantId = tenantId).query()

        val triggerName = request.htmxTriggerName
        val resetsAll = triggerName == "templateId"

        val selectedVariantId = if (resetsAll) {
            variants.firstOrNull { it.isDefault }?.id?.value ?: variants.firstOrNull()?.id?.value ?: ""
        } else {
            request.param("variantId").orElse("")
        }

        val selectedExampleId = if (resetsAll) {
            ""
        } else {
            request.param("exampleId").orElse("")
        }

        // A template change resets the environment to the default: the latest release.
        val selectedEnvironmentId = if (resetsAll) "" else request.param("environmentId").orElse("")

        // If an example is selected, pretty-print its data as test data
        val testData = if (selectedExampleId.isNotBlank()) {
            dataExamples.firstOrNull { it.id == selectedExampleId }?.let {
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(it.data)
            } ?: ""
        } else {
            ""
        }

        return request.htmx {
            onFullPage {
                page("loadtest/new") {
                    "pageTitle" to translator.t("ep.app.loadtest-handler.start-load-test-epistola")
                    "tenantId" to tenantKey
                    "templates" to ListDocumentTemplates(tenantId = tenantId, catalogVersion = null).query()
                    "environments" to ListEnvironments(tenantId = tenantId).query()
                }
            }
            fragment("loadtest/new", "template-options") {
                "variants" to variants
                "dataExamples" to dataExamples
                "environments" to environments
                "selectedVariantId" to selectedVariantId
                "selectedExampleId" to selectedExampleId
                "selectedEnvironmentId" to selectedEnvironmentId
                "testData" to testData
                "tenantId" to tenantKey
            }
        }
    }

    /**
     * Start a new load test.
     */
    fun start(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val tenantId = TenantId(tenantKey)

        val form = request.form {
            field("templateId", label = "ep.app.loadtest.template") {
                required()
                // No asTemplateId() — value is composite "catalogKey/templateKey", parsed manually below
            }
            field("variantId", label = "ep.app.loadtest.variant") {
                required()
                asVariantId()
            }
        }

        if (form.hasErrors()) {
            val errorMessage = form.errors.values.firstOrNull() ?: UiText("ep.app.loadtest-handler.form-validation-failed")
            return request.htmx {
                globalFormError("start-load-test-error", errorMessage)
                onFullPage {
                    val templates = ListDocumentTemplates(tenantId = tenantId, catalogVersion = null).query()
                    val environments = ListEnvironments(tenantId = tenantId).query()
                    page(422, "loadtest/new") {
                        "pageTitle" to translator.t("ep.app.loadtest-handler.start-load-test-epistola")
                        "tenantId" to tenantKey
                        "templates" to templates
                        "environments" to environments
                        "error" to errorMessage
                    }
                }
            }
        }

        // Parse composite templateId (namespace/catalogKey/templateKey)
        val rawTemplateId = form.formData["templateId"] ?: ""
        val templateSlashIdx = rawTemplateId.lastIndexOf('/')
        val templateCatalog = (if (templateSlashIdx > 0) app.epistola.suite.htmx.catalogNamed(TenantId(tenantKey), rawTemplateId.substring(0, templateSlashIdx)) else null)
            ?: return ServerResponse.badRequest().build()
        val templateKeyStr = rawTemplateId.substring(templateSlashIdx + 1)
        val templateKey = TemplateKey.validateOrNull(templateKeyStr) ?: return ServerResponse.badRequest().build()
        val variantKey = form.getVariantId("variantId")!!

        // An environment renders the release it serves; none renders the latest release.
        val params = request.params()
        val environmentIdStr = params.getFirst("environmentId")
        val environmentId = if (!environmentIdStr.isNullOrBlank()) EnvironmentKey.of(environmentIdStr) else null

        val targetCount = request.queryParamInt("targetCount", 100)

        // Parse test data JSON
        val testDataStr = params.getFirst("testData")?.takeIf { it.isNotBlank() } ?: "{}"
        val testData = objectMapper.readTree(testDataStr) as tools.jackson.databind.node.ObjectNode

        try {
            val run = StartLoadTest(
                catalog = templateCatalog,
                templateId = templateKey,
                variantId = variantKey,
                environmentId = environmentId,
                targetCount = targetCount,
                concurrencyLevel = 1, // Legacy field, not used with batch submission
                testData = testData,
            ).execute()

            val url = "/tenants/$tenantKey/load-tests/${run.id}"
            return if (request.isHtmx) {
                request.htmx {
                    dialogRedirect(url)
                    onFullPage { redirect(url) }
                }
            } else {
                redirect(url)
            }
        } catch (e: Exception) {
            val errorMessage = e.message?.let { UiText.verbatim(it) } ?: UiText("ep.app.loadtest-handler.failed-to-start-load-test")

            return request.htmx {
                globalFormError("start-load-test-error", errorMessage)
                onFullPage {
                    val templates = ListDocumentTemplates(tenantId = tenantId, catalogVersion = null).query()
                    val environments = ListEnvironments(tenantId = tenantId).query()
                    page(422, "loadtest/new") {
                        "pageTitle" to translator.t("ep.app.loadtest-handler.start-load-test-epistola")
                        "tenantId" to tenantKey
                        "templates" to templates
                        "environments" to environments
                        "error" to errorMessage
                    }
                }
            }
        }
    }

    /**
     * Show load test run detail with metrics.
     */
    fun detail(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val runId = LoadTestRunKey.of(UUID.fromString(request.pathVariable("runId")))

        val run = GetLoadTestRun(tenantId = tenantKey, runId = runId).query()
            ?: return ServerResponse.notFound().build()

        // Fetch template name for display
        val templateId = TemplateId(run.templateKey, run.catalogId)
        val template = GetDocumentTemplate(id = templateId, catalogVersion = null).query()

        return ServerResponse.ok().page("loadtest/detail") {
            "pageTitle" to translator.t("ep.app.loadtest-handler.load-test-details-epistola")
            "tenantId" to tenantKey
            "run" to run
            "template" to template
        }
    }

    /**
     * HTMX fragment endpoint for polling metrics during test execution.
     */
    fun metrics(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val runId = LoadTestRunKey.of(UUID.fromString(request.pathVariable("runId")))

        val run = GetLoadTestRun(tenantId = tenantKey, runId = runId).query()
            ?: return ServerResponse.notFound().build()

        return request.htmx {
            fragment("loadtest/detail", "metrics-section") {
                "run" to run
            }
            onFullPage { redirect("/tenants/$tenantKey/load-tests/$runId") }
        }
    }

    /**
     * Show detailed request log for a load test run.
     */
    fun requests(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val runId = LoadTestRunKey.of(UUID.fromString(request.pathVariable("runId")))

        val run = GetLoadTestRun(tenantId = tenantKey, runId = runId).query()
            ?: return ServerResponse.notFound().build()

        // Parse pagination params
        val offset = request.queryParamInt("offset", 0)
        val limit = request.queryParamInt("limit", 100)

        val requests = GetLoadTestRequests(
            tenantId = tenantKey,
            runId = runId,
            offset = offset,
            limit = limit,
        ).query()

        return ServerResponse.ok().page("loadtest/requests") {
            "pageTitle" to translator.t("ep.app.loadtest-handler.load-test-request-log-epistola")
            "tenantId" to tenantKey
            "run" to run
            "requests" to requests
            "offset" to offset
            "limit" to limit
        }
    }

    /**
     * Cancel a running load test.
     */
    fun cancel(request: ServerRequest): ServerResponse {
        val tenantKey = TenantKey.of(request.pathVariable("tenantId"))
        val runId = LoadTestRunKey.of(UUID.fromString(request.pathVariable("runId")))

        try {
            CancelLoadTest(tenantId = tenantKey, runId = runId).execute()
        } catch (e: Exception) {
            // Ignore errors (e.g., test already completed)
        }

        // Redirect back to detail page (both HTMX and non-HTMX)
        return redirect("/tenants/$tenantKey/load-tests/$runId")
    }
}
