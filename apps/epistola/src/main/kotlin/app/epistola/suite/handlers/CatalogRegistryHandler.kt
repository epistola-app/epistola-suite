// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.catalog.commands.CatalogImportConflictException
import app.epistola.suite.catalog.commands.CatalogImportDependenciesMissingException
import app.epistola.suite.catalog.commands.CatalogImportValidationException
import app.epistola.suite.catalog.commands.ReleaseReceipt
import app.epistola.suite.catalog.commands.ReleaseRenderingDefaultsTooNewException
import app.epistola.suite.catalog.migrations.CatalogSchemaException
import app.epistola.suite.catalog.namespaces.CatalogNamespaceHolding
import app.epistola.suite.catalog.registry.InstallReleaseRegistryRelease
import app.epistola.suite.catalog.registry.ListReleaseRegistries
import app.epistola.suite.catalog.registry.ListReleaseRegistryReleases
import app.epistola.suite.catalog.registry.PublishReleaseToReleaseRegistry
import app.epistola.suite.catalog.registry.ReleaseRegistryException
import app.epistola.suite.catalog.registry.ReleaseRegistryList
import app.epistola.suite.catalog.releases.CatalogReleaseNotFoundException
import app.epistola.suite.catalog.sources.CatalogSourceUnavailableException
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.queries.ResolveFeatureToggles
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.catalog
import app.epistola.suite.htmx.catalogId
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.PermissionDeniedException
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.requirePermission
import app.epistola.suite.validation.ValidationException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse

/**
 * Moving catalog releases through a release registry (alpha, ADR 0032 section 7, contract ADR 0008):
 * a configured container registry or the Epistola Exchange the tenant is connected to. _Get a
 * release from a registry_ beside importing a file, and _Publish to a registry_ on a release.
 * Offered only when the tenant has a release registry.
 *
 * Getting a release takes [Permission.CATALOG_MANAGE], what [InstallReleaseRegistryRelease] and the
 * archive import it dispatches require: receiving a release writes no draft. A release of a catalog
 * the tenant has already takes [Permission.CATALOG_RELEASE] as well ([ReleaseReceipt]). Publishing
 * takes [Permission.CATALOG_PUBLISH].
 */
@Component
class CatalogRegistryHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    /** The _Get a release_ dialog; with registry, namespace and key given (an update link), its versions too. */
    fun getDialog(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requireInstallPermissions(tenantKey)
        val model = getDialogModel(request, tenantKey)
        return request.htmx {
            fragment("catalogs/registry", "get-dialog") { putAll(model) }
            onFullPage {
                page("catalogs/list") {
                    "activeNavSection" to "catalogs"
                    catalogListModel(tenantKey)
                    "resourceRelocationEnabled" to (ResolveFeatureToggles(tenantKey).query()[KnownFeatures.RESOURCE_RELOCATION] == true)
                    "openDialog" to true
                    "openDialogFragment" to "catalogs/registry :: get-dialog"
                    putAll(model)
                }
            }
        }
    }

    /** The versions a registry holds of the catalog named in the dialog, swapped in below its fields. */
    fun releases(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requireInstallPermissions(tenantKey)
        return fragmentOrPage(request, "catalogs/registry", "releases", releasesModel(request, tenantKey))
    }

    fun install(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requireInstallPermissions(tenantKey)
        val registry = request.param("registry").orElse("")
        val namespace = request.param("namespace").orElse("")
        val catalogKey = request.param("catalogKey").orElse("")
        val version = request.param("version").orElse("").trim()
        if (version.isEmpty()) return installError(request, UiText("ep.app.catalog-registry.choose-release-get"))
        return try {
            val result = InstallReleaseRegistryRelease(tenantKey, registry, namespace, catalogKey, version).execute()
            if (result.aborted) {
                return installError(request, UiText("ep.app.catalog-registry.not-installed-resource", version))
            }
            request.htmx {
                dialogSuccess("catalogs/list", "catalog-list", "/tenants/${tenantKey.value}/catalogs") { catalogListModel(tenantKey) }
                onFullPage { redirect("/tenants/${tenantKey.value}/catalogs?saved=true") }
            }
        } catch (e: Exception) {
            installError(request, refusal(e, UiText("ep.app.catalog-registry.release-could-not")))
        }
    }

    /** The _Publish to a registry_ dialog for one release. */
    fun publishDialog(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CATALOG_PUBLISH)
        val catalog = request.catalog(request.tenantId())
        return fragmentOrPage(
            request,
            "catalogs/registry",
            "publish-dialog",
            mapOf(
                "tenantId" to tenantKey,
                "catalogId" to catalog.address,
                "version" to request.param("version").orElse(""),
                "registries" to ListReleaseRegistries(tenantKey).query(),
            ),
        )
    }

    fun publish(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CATALOG_PUBLISH)
        val catalog = request.catalog(request.tenantId())
        val version = request.param("version").orElse("").trim()
        val registry = request.param("registry").orElse("")
        return try {
            val published = PublishReleaseToReleaseRegistry(catalog, version, registry).execute()
            request.htmx {
                dialogReveal("catalogs/registry", "publish-done", "#registry-publish-form") { "publication" to published }
                onFullPage { redirect("/tenants/${tenantKey.value}/catalogs/${catalog.address}/releases/$version") }
            }
        } catch (e: Exception) {
            request.htmx {
                dialogFormError("registry-publish-error", refusal(e, UiText("ep.app.catalog-registry.release-could-not-published")))
                onFullPage { redirect("/tenants/${tenantKey.value}/catalogs/${catalog.address}/releases/$version") }
            }
        }
    }

    private fun getDialogModel(request: ServerRequest, tenantKey: TenantKey): Map<String, Any?> {
        val registries = ListReleaseRegistries(tenantKey).query()
        val asked = request.param("namespace").isPresent && request.param("catalogKey").isPresent
        return mapOf(
            "tenantId" to tenantKey,
            "registries" to registries,
            "registry" to (request.param("registry").orElse(null) ?: registries.registries.firstOrNull()?.name),
            "namespace" to request.param("namespace").orElse(""),
            "catalogKey" to request.param("catalogKey").orElse(""),
        ) + if (asked && registries.available) releasesModel(request, tenantKey) else emptyMap()
    }

    private fun releasesModel(request: ServerRequest, tenantKey: TenantKey): Map<String, Any?> {
        val registry = request.param("registry").orElse(null)
            ?: ListReleaseRegistries(tenantKey).query().registries.firstOrNull()?.name.orEmpty()
        val namespace = request.param("namespace").orElse("").trim()
        val catalogKey = request.param("catalogKey").orElse("").trim()
        val base = mapOf("tenantId" to tenantKey, "asked" to true)
        if (namespace.isEmpty() || catalogKey.isEmpty()) return base + ("releasesError" to UiText("ep.app.catalog-registry.enter-catalogs-namespace"))
        return try {
            val found = ListReleaseRegistryReleases(tenantKey, registry, namespace, catalogKey).query()
            // A release of a catalog the tenant has already is releasing (EPIS-2026-011): the form goes,
            // and the dialog says why. A conflicting catalog is said by the listing itself.
            val receiptRefusal = if (found.installable) {
                runCatching { CatalogKey.of(found.catalogKey) }.getOrNull()?.let { ReleaseReceiptText.refusal(CatalogId(found.namespace, it, TenantId(tenantKey))) }
            } else {
                null
            }
            base + mapOf("found" to found, "receiptRefusal" to receiptRefusal, "canGet" to (found.installable && receiptRefusal == null))
        } catch (e: Exception) {
            base + ("releasesError" to refusal(e, UiText("ep.app.catalog-registry.could-not-asked")))
        }
    }

    /** A refusal in words for the dialog; anything unexpected is logged and named as such. */
    private fun refusal(e: Exception, unexpected: UiText): UiText = when (e) {
        is ValidationException -> UiText.error(e)

        is ReleaseRegistryException -> e.message?.let { UiText.verbatim(it) } ?: unexpected

        is CatalogSourceUnavailableException -> e.message?.let { UiText.verbatim(it) } ?: unexpected

        is CatalogImportConflictException -> e.message?.let { UiText.verbatim(it) } ?: unexpected

        is CatalogImportDependenciesMissingException ->
            UiText("ep.app.catalog-registry.release-needs-releases", e.missing.joinToString { "${it.catalogKey} ${it.releaseVersion}" })

        is CatalogImportValidationException -> UiText("ep.app.catalog-registry.releases-archive-not", e.message)

        is CatalogSchemaException -> e.message?.let { UiText.verbatim(it) } ?: unexpected

        is ReleaseRenderingDefaultsTooNewException -> e.message?.let { UiText.verbatim(it) } ?: unexpected

        is CatalogReleaseNotFoundException -> e.message?.let { UiText.verbatim(it) } ?: unexpected

        is PermissionDeniedException -> ReleaseReceiptText.of(e) ?: e.message?.let { UiText.verbatim(it) } ?: unexpected

        is IllegalArgumentException -> e.message?.let { UiText.verbatim(it) } ?: unexpected

        else -> {
            log.warn("Catalog registry action failed action=\"{}\" reason=\"{}\"", unexpected, e.message, e)
            UiText("ep.app.catalog-registry.unexpected-detail", unexpected, e.message.orEmpty())
        }
    }

    private fun installError(request: ServerRequest, message: UiText): ServerResponse = request.htmx {
        dialogFormError("registry-install-error", message)
        onFullPage { redirect("/tenants/${request.tenantId().key.value}/catalogs") }
    }

    private fun requireInstallPermissions(tenantKey: TenantKey) {
        requirePermission(tenantKey, Permission.CATALOG_MANAGE)
    }

    companion object {
        /**
         * Whether the release page offers _Publish to a registry_ ([RegistryPublishOffer.available]),
         * and why not when only the namespace stands in the way ([RegistryPublishOffer.refusal]): the
         * tenant has a release registry, the principal may publish, and the tenant holds the catalog's
         * namespace (a catalog received from elsewhere keeps its publisher's, ADR 0034). The one name
         * the template gates on.
         */
        fun publishOffer(tenantKey: TenantKey, registries: ReleaseRegistryList, holding: CatalogNamespaceHolding): RegistryPublishOffer {
            val mayPublish = registries.available && SecurityContext.current().hasPermission(tenantKey, Permission.CATALOG_PUBLISH)
            return RegistryPublishOffer(available = mayPublish && holding.held, refusal = holding.refusal?.takeIf { mayPublish })
        }

        /** Whether the catalogs page offers _Get a release from a registry_. */
        fun canInstall(tenantKey: TenantKey, registries: ReleaseRegistryList): Boolean = registries.available &&
            SecurityContext.current().hasPermission(tenantKey, Permission.CATALOG_MANAGE)
    }
}

/** _Publish to a registry_ on a release: offered when [available]; otherwise [refusal] says why, when it is the namespace. */
data class RegistryPublishOffer(val available: Boolean, val refusal: String?)
