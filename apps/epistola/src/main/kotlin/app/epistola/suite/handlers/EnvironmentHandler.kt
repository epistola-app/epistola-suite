// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.environments

import app.epistola.catalog.protocol.TemplateResource
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.catalog.releases.CatalogDraft
import app.epistola.suite.catalog.releases.GetReleasedResource
import app.epistola.suite.catalog.releases.ListReleaseResources
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.EnvironmentId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.environments.DeploymentLogEntry
import app.epistola.suite.environments.EnvironmentDeploymentRefusedException
import app.epistola.suite.environments.commands.CreateEnvironment
import app.epistola.suite.environments.commands.DeleteEnvironment
import app.epistola.suite.environments.commands.DeployCatalogRelease
import app.epistola.suite.environments.commands.UndeployCatalogRelease
import app.epistola.suite.environments.commands.UpdateEnvironment
import app.epistola.suite.environments.queries.GetEnvironment
import app.epistola.suite.environments.queries.GetEnvironmentLatest
import app.epistola.suite.environments.queries.ListDeployableReleases
import app.epistola.suite.environments.queries.ListDeploymentHistory
import app.epistola.suite.environments.queries.ListDeployments
import app.epistola.suite.environments.queries.ListDraftDeployments
import app.epistola.suite.environments.queries.ListEnvironments
import app.epistola.suite.environments.queries.ListImplicitDeployments
import app.epistola.suite.generation.release.CatalogSelection
import app.epistola.suite.handlers.CatalogPages
import app.epistola.suite.handlers.DeployRefusalView
import app.epistola.suite.handlers.DeploymentUsageText
import app.epistola.suite.htmx.CatalogSegment
import app.epistola.suite.htmx.ModelBuilder
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.environmentId
import app.epistola.suite.htmx.executeOrFormError
import app.epistola.suite.htmx.form
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.queryParam
import app.epistola.suite.htmx.redirect
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.i18n.Translator
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.requirePermission
import app.epistola.suite.tenants.queries.GetTenant
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.time.OffsetDateTime

@Component
class EnvironmentHandler(
    private val objectMapper: ObjectMapper,
    private val translator: Translator,
) {
    fun list(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val tenant = GetTenant(tenantId.key).query() ?: return ServerResponse.notFound().build()
        val environments = ListEnvironments(tenantId = tenantId).query()
        return ServerResponse.ok().page("environments/list") {
            "pageTitle" to translator.t("ep.app.operations.environments-page-title")
            "tenant" to tenant
            "tenantId" to tenantId.key
            "environments" to environments
        }
    }

    fun search(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val searchTerm = request.queryParam("q")
        val environments = ListEnvironments(tenantId = tenantId, searchTerm = searchTerm).query()
        return request.htmx {
            fragment("environments/list", "rows") {
                "tenantId" to tenantId.key
                "environments" to environments
                // Lets the fragment tell "no matches" apart from "none yet". A search swaps only
                // this fragment, so the distinction has to reach it.
                "searchTerm" to searchTerm.orEmpty()
            }
            onFullPage { redirect("/tenants/${tenantId.key}/environments") }
        }
    }

    fun newForm(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.TENANT_SETTINGS)
        return request.htmx {
            // In-app trigger (hx-get → #dialog-mount): just the dialog fragment.
            fragment("environments/new", "dialog") {
                "tenantId" to tenantId.key
            }
            // Direct navigation / boost: the host list page with the dialog
            // embedded in its mount (openDialog=true), opened on load by the JS.
            onFullPage {
                page("environments/list") {
                    listModel(tenantId)
                    "openDialog" to true
                }
            }
        }
    }

    fun create(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.TENANT_SETTINGS)

        val form = request.form {
            field("slug", label = "ep.app.operations.environment-id") {
                required()
                asEnvironmentId()
                newResourceKey("Environment")
            }
            field("name", label = "ep.app.operations.name") {
                required()
                maxLength(100)
            }
            field("production") {}
        }

        // Field validation and the command-level failure (duplicate slug) both
        // land as `errors` on the FormData, so they share one error path.
        val result = if (form.hasErrors()) {
            form
        } else {
            form.executeOrFormError {
                CreateEnvironment(
                    id = EnvironmentId(form.getEnvironmentId("slug")!!, tenantId),
                    name = form["name"],
                    production = form["production"] == "true",
                ).execute()
            }
        }

        if (result.hasErrors()) {
            return request.htmx {
                // Re-render the form inside the dialog (retargeted to the form,
                // not the list) with inline errors + preserved values. `tenantId`
                // is prefill the form needs for its th:hx-post URL.
                dialogFieldErrors(
                    template = "environments/new",
                    fragmentName = "environment-form",
                    formTarget = "#create-environment-form",
                    formData = result,
                ) {
                    "tenantId" to tenantId.key
                }
                onFullPage {
                    page(422, "environments/list") {
                        listModel(tenantId)
                        "openDialog" to true
                        "formData" to result.formData
                        "errors" to result.errors
                    }
                }
            }
        }

        val environments = ListEnvironments(tenantId = tenantId).query()
        return request.htmx {
            // Success: close the dialog + refresh the list out-of-band. Global
            // attributes the list fragment needs (`auth` for permission checks)
            // are injected by HtmxFragmentModelContributor on the OOB render path.
            dialogSuccess("environments/list", "environment-list", "/tenants/${tenantId.key}/environments") {
                "tenantId" to tenantId.key
                "environments" to environments
            }
            onFullPage { redirect("/tenants/${tenantId.key}/environments") }
        }
    }

    fun delete(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val environmentId = request.environmentId(tenantId)
            ?: return ServerResponse.badRequest().build()

        try {
            DeleteEnvironment(id = environmentId).execute()
        } catch (e: EnvironmentInUseException) {
            return ServerResponse.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("error" to e.message))
        }

        // Refresh the whole list region so the last delete flips to the empty
        // state (the empty-state lives in `environment-list`, outside the rows
        // tbody). Direct targeted swap into #environment-list (outerHTML), not
        // an OOB swap, so `oob` stays unset and hx-swap-oob renders null.
        val environments = ListEnvironments(tenantId = tenantId).query()
        return request.htmx {
            fragment("environments/list", "environment-list") {
                "tenantId" to tenantId.key
                "environments" to environments
            }
            onFullPage { redirect("/tenants/${tenantId.key}/environments") }
        }
    }

    /**
     * An environment: every release of each catalog it serves, a way to deploy another, and what it
     * served over time, with each earlier release offered again where it can still be deployed.
     */
    fun detail(request: ServerRequest): ServerResponse = detail(request, error = null)

    private fun detail(request: ServerRequest, error: UiText?, refusal: DeployRefusalView? = null): ServerResponse {
        val tenantId = request.tenantId()
        val environmentId = request.environmentId(tenantId) ?: return ServerResponse.notFound().build()
        val environment = GetEnvironment(environmentId).query() ?: return ServerResponse.notFound().build()

        val deployable = ListDeployableReleases(tenantId.key).query()
        val catalogs = ListCatalogs(tenantId.key).query()

        // Each catalog is told apart, and linked, by its address (ADR 0034, section 9). A history
        // entry from before entries named their namespace is linked by key alone.
        fun segment(key: CatalogKey, namespace: String?): String = if (!namespace.isNullOrEmpty()) "$namespace/${key.value}" else key.value
        fun segment(catalog: app.epistola.suite.common.ids.CatalogId): String = catalog.address
        fun idOf(namespace: String, key: CatalogKey) = app.epistola.suite.common.ids.CatalogId(namespace, key, tenantId)
        val allNames = catalogs.associate { it.catalogId to it.name }
        fun nameOf(key: CatalogKey, namespace: String?): String = namespace?.let { allNames[idOf(it, key)] } ?: catalogs.singleOrNull { it.id == key }?.name ?: key.value
        val served = ListDeployments(tenantId.key, environmentKey = environmentId.key).query().filter { !it.isDraft }
        val servedReleases = served.map { idOf(it.namespace, it.catalogKey) to it.version }.toSet()
        val deployableSet = deployable.map { idOf(it.namespace, it.catalogKey) to it.version }.toSet()

        val history = ListDeploymentHistory(environmentId).query().map { entry ->
            val address = entry.namespace?.let { idOf(it, entry.catalogKey) }
            DeploymentHistoryView(
                catalogKey = segment(entry.catalogKey, entry.namespace),
                catalogName = nameOf(entry.catalogKey, entry.namespace),
                deployed = entry.action == DeploymentAction.DEPLOYED,
                change = historyText(entry, nameOf(entry.catalogKey, entry.namespace)),
                version = entry.version,
                previousVersion = entry.previousVersion,
                changedAt = entry.changedAt,
                changedByName = entry.changedByName,
                // Offered again only when deploying it would change something and can succeed:
                // the release still kept its content, and the environment does not serve it now.
                // A draft deployed or undeployed names no release to deploy again.
                redeployable = entry.version != null && address != null &&
                    entry.action in setOf(DeploymentAction.DEPLOYED, DeploymentAction.UNDEPLOYED) &&
                    (address to entry.version) in deployableSet &&
                    (address to entry.version) !in servedReleases,
            )
        }

        val implicit = ListImplicitDeployments(tenantId.key, environmentId.key).query().map { used ->
            ImplicitReleaseView(
                catalogKey = segment(used.catalog),
                catalogName = allNames[used.catalog] ?: used.catalogKey.value,
                version = used.version,
                neededBy = used.neededBy.map { allNames[it] ?: it.key.value },
            )
        }

        // What a request naming no version gets here, per catalog: the draft it serves, or the highest release.
        val latest = GetEnvironmentLatest(tenantId.key, environmentId.key).query()
        val drafts = ListDraftDeployments(tenantId.key, environmentKey = environmentId.key).query()

        return ServerResponse.ok().page("environments/detail") {
            "pageTitle" to translator.t("ep.app.operations.environment-page-title", environment.name)
            "tenantId" to tenantId.key
            "environment" to environment
            "error" to error
            "refusal" to refusal
            "deployments" to served.map { deployment ->
                val address = idOf(deployment.namespace, deployment.catalogKey)
                ServedReleaseView(
                    catalogKey = segment(address),
                    catalogName = allNames[address] ?: deployment.catalogKey.value,
                    version = requireNotNull(deployment.version),
                    deployedAt = deployment.deployedAt,
                    documentsRequested = deployment.documentsRequested,
                    lastUsedAt = deployment.lastUsedAt,
                    latest = (latest[address] as? CatalogSelection.Release)?.version == deployment.version,
                )
            }
            // The drafts it serves, live: documents naming no version come from them.
            "following" to drafts.map { draft ->
                FollowedDraftView(
                    catalogKey = segment(draft.catalogKey, draft.namespace),
                    catalogName = nameOf(draft.catalogKey, draft.namespace),
                    draftLabel = draft.draftLabel,
                    href = CatalogPages.draft(tenantId, CatalogSegment(draft.catalogKey, draft.draftId, draft.namespace)),
                )
            }
            "releaseGroups" to deployable.groupBy { idOf(it.namespace, it.catalogKey) }.map { (catalog, releases) ->
                ReleaseGroupView(
                    catalogKey = segment(catalog),
                    catalogName = releases.first().catalogName,
                    versions = releases.map { it.version },
                    // A HashSet, not Kotlin's EmptySet, whose class the template's `contains` cannot reach.
                    servedVersions = releases.map { it.version }.filterTo(HashSet()) { (catalog to it) in servedReleases },
                )
            }
            "history" to history
            // Templates of what is deployed, to try one here as an application would get it.
            "tryTemplates" to served.flatMap { deployment ->
                val version = requireNotNull(deployment.version)
                val address = idOf(deployment.namespace, deployment.catalogKey)
                // The list reads the release's rows only, no content (ADR 0033).
                ListReleaseResources(address, version, "template").query()
                    .map { template ->
                        TryTemplateView(
                            value = "${segment(address)}@$version/${template.key}",
                            label = "${allNames[address] ?: deployment.catalogKey.value} v$version: ${template.name}",
                        )
                    }
            }
            // Used here without being deployed: what the deployed versions are pinned to.
            "implicit" to implicit
        }
    }

    /**
     * Deploys the chosen release, given as `catalog@version`, beside what the environment serves.
     * With `includeDependencies`, the releases of other catalogs it renders with are deployed along.
     * Refusals stay on the page; one for missing dependencies lists them, and offers deploying them
     * along when that would succeed.
     */
    fun deploy(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val environmentId = request.environmentId(tenantId) ?: return ServerResponse.notFound().build()
        val release = request.param("release").orElse("").trim()
        // `[namespace/]catalog@version`: a catalog whose key another shares is named by namespace too (ADR 0034).
        val catalog = resolve(tenantId, CatalogSegment.parseOrNull(release.substringBefore('@', missingDelimiterValue = "")))
        val version = release.substringAfter('@', missingDelimiterValue = "")
        if (catalog == null || version.isEmpty()) return detail(request, error = UiText("ep.app.operations.choose-deploy"))
        val includeDependencies = request.param("includeDependencies").orElse("") == "true"
        // Beside what the environment serves, unless the deployer chose to stop using the others.
        val replace = request.param("replace").orElse("") == "true"
        return try {
            DeployCatalogRelease(environmentId, catalog, version, includeDependencies, replace = replace).execute()
            redirectTo(environmentId)
        } catch (failure: ReleaseNotDeployableException) {
            detail(request, error = failure.message?.let { UiText.verbatim(it) })
        } catch (failure: ReleaseDependenciesMissingException) {
            detail(
                request,
                error = null,
                refusal = DeployRefusalView.of(
                    failure,
                    deployUrl = "/tenants/${tenantId.key.value}/environments/${environmentId.key.value}/deployments",
                    fields = mapOf("release" to release),
                ),
            )
        }
    }

    /** `POST /{environmentId}/drafts/{catalogId}/undeploy`: stops serving the catalog's draft here. */
    fun undeployDraft(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.ENVIRONMENT_DEPLOY)
        val environmentId = request.environmentId(tenantId) ?: return ServerResponse.notFound().build()
        val catalog = pathCatalog(request, tenantId) ?: return ServerResponse.notFound().build()
        ListDraftDeployments(tenantId.key, catalog, environmentId.key).query().singleOrNull()?.let {
            UndeployCatalogRelease(environmentId, catalog, it.draftId).execute()
        }
        return redirectTo(environmentId)
    }

    /** `POST /{environmentId}/production` with `production` (`true` or `false`): marks it, or not. */
    fun setProduction(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.TENANT_SETTINGS)
        val environmentId = request.environmentId(tenantId) ?: return ServerResponse.notFound().build()
        val environment = GetEnvironment(environmentId).query() ?: return ServerResponse.notFound().build()
        return try {
            UpdateEnvironment(environmentId, environment.name, production = request.param("production").orElse("") == "true").execute()
            redirectTo(environmentId)
        } catch (e: EnvironmentDeploymentRefusedException) {
            detail(request, error = e.message?.let { UiText.verbatim(it) })
        }
    }

    /** A draft by its name; the next release, which has none, in the viewer's language. */
    private fun draftName(label: String?): UiText = if (label == null || label == CatalogDraft.NEXT_LABEL) UiText("ep.app.workspace.next-release") else UiText.verbatim(label)

    private fun historyText(entry: DeploymentLogEntry, catalogName: String): UiText = when (entry.action) {
        DeploymentAction.DEPLOYED -> entry.version?.let { UiText("ep.app.operations.history.deployed", catalogName, it) }
            ?: UiText("ep.app.operations.history.deployed-draft", draftName(entry.draftLabel), catalogName)

        DeploymentAction.UNDEPLOYED -> entry.version?.let { UiText("ep.app.operations.history.undeployed", catalogName, it) }
            ?: UiText("ep.app.operations.history.undeployed-draft", draftName(entry.draftLabel), catalogName)

        DeploymentAction.RELEASED -> UiText("ep.app.operations.history.released", draftName(entry.draftLabel), catalogName, entry.version)
    }

    /** Stops the environment serving one release of a catalog, given as the `version` field. */
    fun undeploy(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val environmentId = request.environmentId(tenantId) ?: return ServerResponse.notFound().build()
        val catalog = pathCatalog(request, tenantId) ?: return ServerResponse.notFound().build()
        val version = request.param("version").orElse("").trim()
        if (version.isEmpty()) return detail(request, error = UiText("ep.app.operations.choose-undeploy"))
        UndeployCatalogRelease(environmentId, catalog, version).execute()
        return redirectTo(environmentId)
    }

    /**
     * `GET /{environmentId}/try?template=catalog@version/template`: a PDF of the template as this
     * environment serves it, made with its first example data, so a document can be tried without
     * calling the API. Rendered on the spot ([PreviewDocument]); nothing is stored.
     */
    fun tryDocument(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        requirePermission(tenantId.key, Permission.DOCUMENT_GENERATE)
        val environmentId = request.environmentId(tenantId) ?: return ServerResponse.notFound().build()
        val choice = request.param("template").orElse("")
        // `[namespace/]catalog@version/template` (ADR 0034).
        val catalog = resolve(tenantId, CatalogSegment.parseOrNull(choice.substringBefore('@', missingDelimiterValue = "")))
        val catalogKey = catalog?.key
        val released = choice.substringAfter('@', missingDelimiterValue = "")
        val version = released.substringBefore('/', missingDelimiterValue = "")
        val templateKey = TemplateKey.validateOrNull(released.substringAfter('/', missingDelimiterValue = ""))
        if (catalog == null || catalogKey == null || version.isEmpty() || templateKey == null) return detail(request, error = UiText("ep.app.operations.choose-template"))

        val template = GetReleasedResource(catalog, version, "template", templateKey.value).query() as? TemplateResource
            ?: return detail(request, error = UiText("ep.app.operations.release-no-template", version, catalogKey.value, templateKey.value))
        val data = template.dataExamples?.firstOrNull()?.data?.let { objectMapper.valueToTree<ObjectNode>(it) } ?: objectMapper.createObjectNode()
        val pdf = try {
            PreviewDocument(
                catalog = catalog,
                templateId = templateKey,
                data = data,
                releaseVersion = version,
                environmentId = environmentId.key,
                catalogVersion = null,
            ).query()
        } catch (e: RuntimeException) {
            return detail(request, error = UiText("ep.app.operations.document-failed", e.message))
        }
        return ServerResponse.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .header("Content-Disposition", "inline; filename=\"${templateKey.value}-$version.pdf\"")
            .body(pdf)
    }

    /** The catalog a `[namespace/]key` choice names: by its address, or by key alone the tenant's one catalog with it. */
    private fun resolve(tenantId: app.epistola.suite.common.ids.TenantId, segment: CatalogSegment?): app.epistola.suite.common.ids.CatalogId? {
        segment ?: return null
        return segment.namespace?.let { segment.catalogIn(tenantId) }
            ?: app.epistola.suite.catalog.queries.FindCatalogsByKey(tenantId.key, segment.key).query().only
    }

    /** The catalog of a `…/{catalogNamespace}/{catalogId}/undeploy` path, or of `…/{catalogId}/undeploy` while the key names one. */
    private fun pathCatalog(request: ServerRequest, tenantId: app.epistola.suite.common.ids.TenantId): app.epistola.suite.common.ids.CatalogId? {
        val key = CatalogKey.validateOrNull(request.pathVariable("catalogId")) ?: return null
        return resolve(tenantId, CatalogSegment(key, namespace = request.pathVariables()[app.epistola.suite.htmx.CATALOG_NAMESPACE_VARIABLE]))
    }

    private fun redirectTo(environmentId: EnvironmentId): ServerResponse = redirect("/tenants/${environmentId.tenantKey.value}/environments/${environmentId.key.value}")

    /** One release of a catalog the environment serves. */
    data class ServedReleaseView(
        val catalogKey: String,
        val catalogName: String,
        val version: String,
        val deployedAt: OffsetDateTime,
        /** Generation requests through this environment accepted for it since it was deployed. */
        val documentsRequested: Long = 0,
        /** When the last was; null when none was, so it may be safe to undeploy. */
        val lastUsedAt: OffsetDateTime? = null,
        /** How much it is used, as people read it. */
        val usage: UiText = DeploymentUsageText.of(documentsRequested, lastUsedAt),
        /** What a request naming no version gets here. */
        val latest: Boolean = false,
    )

    /** A template of a deployed version that can be tried here: `catalog@version/template`, and how it reads. */
    data class TryTemplateView(val value: String, val label: String)

    /** A draft the environment follows, live. */
    data class FollowedDraftView(val catalogKey: String, val catalogName: String, val draftLabel: String, val href: String)

    /** One catalog's deployable releases, newest first, and those the environment serves. */
    data class ReleaseGroupView(
        val catalogKey: String,
        val catalogName: String,
        val versions: List<String>,
        val servedVersions: Set<String>,
    )

    /** One change in the environment's history, and whether its release can be deployed again. */
    data class DeploymentHistoryView(
        val catalogKey: String,
        val catalogName: String,
        val deployed: Boolean,
        /** The change as people read it. */
        val change: UiText,
        val version: String?,
        val previousVersion: String?,
        val changedAt: OffsetDateTime,
        val changedByName: String?,
        val redeployable: Boolean,
    )

    /** The full-page list model (shared by the newForm / create non-HTMX branches). */
    private fun ModelBuilder.listModel(tenantId: TenantId) {
        "pageTitle" to translator.t("ep.app.operations.environments-page-title")
        "tenant" to GetTenant(tenantId.key).query()
        "tenantId" to tenantId.key
        "environments" to ListEnvironments(tenantId = tenantId).query()
    }
}

/** A release an environment uses because [neededBy] (catalog names of what it deploys) are pinned to it. */
data class ImplicitReleaseView(val catalogKey: String, val catalogName: String, val version: String, val neededBy: List<String>)
