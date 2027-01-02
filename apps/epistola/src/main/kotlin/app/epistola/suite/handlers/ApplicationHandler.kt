// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.apikeys.commands.CreateApiKey
import app.epistola.suite.apikeys.commands.RevokeApiKey
import app.epistola.suite.apikeys.queries.ListApiKeys
import app.epistola.suite.applications.Application
import app.epistola.suite.applications.MAX_APPLICATION_DESCRIPTION_LENGTH
import app.epistola.suite.applications.commands.CreateApplication
import app.epistola.suite.applications.commands.DeleteApplication
import app.epistola.suite.applications.commands.SetApplicationEmbedOrigins
import app.epistola.suite.applications.commands.SetApplicationReturnUrls
import app.epistola.suite.applications.commands.SetUnattributedDocumentsOwner
import app.epistola.suite.applications.commands.UpdateApplication
import app.epistola.suite.applications.queries.GetApplication
import app.epistola.suite.applications.queries.ListApplications
import app.epistola.suite.common.ids.ApiKeyKey
import app.epistola.suite.common.ids.ApplicationKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.documents.interactive.InteractiveGenerationProperties
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.queries.ResolveFeatureToggles
import app.epistola.suite.htmx.BrowserZone
import app.epistola.suite.htmx.FormData
import app.epistola.suite.htmx.ModelBuilder
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.form
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.redirect
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.TenantRole
import app.epistola.suite.security.requirePermission
import app.epistola.suite.validation.ValidationException
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import java.time.LocalDate
import java.time.format.DateTimeParseException

/**
 * The tenant's applications and their API keys (ADR 0054). An application is a calling system: it
 * holds the roles its keys act with and owns the documents it requests. Keys are created and
 * revoked on the application's page, so rotating one never changes who owns the documents.
 */
@Component
class ApplicationHandler(
    private val interactiveProperties: InteractiveGenerationProperties,
) {

    fun list(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        return ServerResponse.ok().page("applications/list") { listModel(tenantKey) }
    }

    fun newForm(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        return request.htmx {
            fragment("applications/new", "dialog") { newFormModel(tenantKey) }
            onFullPage {
                page("applications/list") {
                    listModel(tenantKey)
                    newFormModel(tenantKey)
                    "openDialog" to true
                }
            }
        }
    }

    fun create(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)

        val form = request.form {
            field("name", label = "ep.common.name") {
                required()
                maxLength(100)
            }
            field("description", label = "ep.common.form.description") { maxLength(MAX_APPLICATION_DESCRIPTION_LENGTH) }
        }
        val selectedRoleNames = request.params()["roles"].orEmpty()
        val roles = selectedRoleNames.mapNotNull { name -> runCatching { TenantRole.valueOf(name) }.getOrNull() }.toSet()
        val seesAllDocuments = request.param("seesAllDocuments").map { it == "true" }.orElse(false)

        val errors = form.errors.toMutableMap()
        if (roles.isEmpty()) errors["roles"] = UiText("ep.app.application.select-least-one")
        if ((roles - grantableRoles(tenantKey)).isNotEmpty()) errors["roles"] = UiText("ep.app.application.only-grant-roles")

        val created = if (errors.isEmpty()) {
            try {
                CreateApplication(tenantKey, form["name"], form["description"], roles, seesAllDocuments).execute()
            } catch (e: ValidationException) {
                errors[e.field] = UiText.error(e)
                null
            }
        } else {
            null
        }

        if (created == null) {
            val formData = FormData(form.formData, errors)
            return request.htmx {
                dialogFieldErrors(
                    template = "applications/new",
                    fragmentName = "application-form",
                    formTarget = "#create-application-form",
                    formData = formData,
                ) {
                    newFormModel(tenantKey)
                    "selectedRoles" to selectedRoleNames
                    "seesAllDocuments" to seesAllDocuments
                }
                onFullPage {
                    page(422, "applications/list") {
                        listModel(tenantKey)
                        newFormModel(tenantKey)
                        "openDialog" to true
                        "selectedRoles" to selectedRoleNames
                        "seesAllDocuments" to seesAllDocuments
                        "formData" to formData.formData
                        "errors" to errors
                    }
                }
            }
        }

        // A new application has no key yet: its page is where the first one is created.
        val detailUrl = detailUrl(tenantKey, created.id)
        return request.htmx {
            dialogRedirect(detailUrl)
            onFullPage { redirect(detailUrl) }
        }
    }

    fun detail(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        val application = application(request) ?: return ServerResponse.notFound().build()
        return ServerResponse.ok().page("applications/detail") { detailModel(tenantKey, application) }
    }

    /** Switches whether the application sees every document of the tenant, or only its own. */
    fun updateDocuments(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        val application = application(request) ?: return ServerResponse.notFound().build()
        val seesAll = request.param("seesAllDocuments").map { it == "true" }.orElse(false)
        UpdateApplication(tenantKey, application.id, application.name, application.description, seesAll).execute()
        return redirect(detailUrl(tenantKey, application.id))
    }

    fun editForm(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        val application = application(request) ?: return ServerResponse.notFound().build()
        return request.htmx {
            fragment("applications/edit", "dialog") { editModel(tenantKey, application, selectedRoles = null) }
            onFullPage {
                page("applications/detail") {
                    detailModel(tenantKey, application)
                    editModel(tenantKey, application, selectedRoles = null)
                    "openDialog" to EDIT_DIALOG
                }
            }
        }
    }

    /**
     * Renames the application, changes its description, or its roles — which every one of its keys
     * acts with from then on. Its keys and documents stay as they are.
     */
    fun edit(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        val application = application(request) ?: return ServerResponse.notFound().build()

        val form = request.form {
            field("name", label = "ep.common.name") {
                required()
                maxLength(100)
            }
            field("description", label = "ep.common.form.description") { maxLength(MAX_APPLICATION_DESCRIPTION_LENGTH) }
        }
        val selectedRoleNames = request.params()["roles"].orEmpty()
        val roles = selectedRoleNames.mapNotNull { name -> runCatching { TenantRole.valueOf(name) }.getOrNull() }.toSet()
        val errors = form.errors.toMutableMap()
        if (roles.isEmpty()) errors["roles"] = UiText("ep.app.application.select-least-one")
        if (errors.isEmpty()) {
            try {
                UpdateApplication(tenantKey, application.id, form["name"], form["description"], application.seesAllDocuments, roles).execute()
            } catch (e: ValidationException) {
                errors[e.field] = UiText.error(e)
            }
        }

        if (errors.isNotEmpty()) {
            val formData = FormData(form.formData, errors)
            return request.htmx {
                dialogFieldErrors(
                    template = "applications/edit",
                    fragmentName = "edit-form",
                    formTarget = "#edit-application-form",
                    formData = formData,
                ) { editModel(tenantKey, application, selectedRoleNames) }
                onFullPage {
                    page(422, "applications/detail") {
                        detailModel(tenantKey, application)
                        editModel(tenantKey, application, selectedRoleNames)
                        "openDialog" to EDIT_DIALOG
                        "formData" to formData.formData
                        "errors" to errors
                    }
                }
            }
        }

        val detailUrl = detailUrl(tenantKey, application.id)
        return request.htmx {
            dialogRedirect(detailUrl)
            onFullPage { redirect(detailUrl) }
        }
    }

    /** `GET …/{applicationId}/return-urls`: the dialog that edits where the application's forms may return to. */
    fun returnUrlsForm(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        val application = application(request) ?: return ServerResponse.notFound().build()
        return request.htmx {
            fragment(RETURN_URLS_DIALOG, "dialog") { returnUrlsModel(tenantKey, application) }
            onFullPage { redirect(detailUrl(tenantKey, application.id)) }
        }
    }

    /**
     * `POST …/{applicationId}/return-urls`: replaces the starts of the URLs the application's forms
     * may send a person back to, one per line ([SetApplicationReturnUrls]).
     */
    fun saveReturnUrls(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        val application = application(request) ?: return ServerResponse.notFound().build()
        val form = request.form { field("urls") { maxLength(MAX_RETURN_URLS_TEXT) } }
        val urls = form["urls"].lines().map { it.trim() }.filter { it.isNotEmpty() }
        val errors = form.errors.toMutableMap()
        if (errors.isEmpty()) {
            try {
                SetApplicationReturnUrls(tenantKey, application.id, urls).execute()
            } catch (e: ValidationException) {
                errors["urls"] = UiText.error(e)
            }
        }
        if (errors.isNotEmpty()) {
            return request.htmx {
                dialogFieldErrors(
                    template = RETURN_URLS_DIALOG,
                    fragmentName = "return-urls-form",
                    formTarget = "#return-urls-form",
                    formData = FormData(form.formData, errors),
                ) { returnUrlsModel(tenantKey, application) }
                onFullPage { redirect(detailUrl(tenantKey, application.id)) }
            }
        }
        val detailUrl = detailUrl(tenantKey, application.id)
        return request.htmx {
            dialogRedirect(detailUrl)
            onFullPage { redirect(detailUrl) }
        }
    }

    /** `GET …/{applicationId}/embed-origins`: the dialog that edits whose pages may show the application's forms. */
    fun embedOriginsForm(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        val application = application(request) ?: return ServerResponse.notFound().build()
        return request.htmx {
            fragment(EMBED_ORIGINS_DIALOG, "dialog") { embedOriginsModel(tenantKey, application) }
            onFullPage { redirect(detailUrl(tenantKey, application.id)) }
        }
    }

    /**
     * `POST …/{applicationId}/embed-origins`: replaces the origins whose pages may show the
     * application's forms in a frame, one per line ([SetApplicationEmbedOrigins]).
     */
    fun saveEmbedOrigins(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        val application = application(request) ?: return ServerResponse.notFound().build()
        val form = request.form { field("origins") { maxLength(MAX_EMBED_ORIGINS_TEXT) } }
        val origins = form["origins"].lines().map { it.trim() }.filter { it.isNotEmpty() }
        val errors = form.errors.toMutableMap()
        // Said here as well as by the command, whose messages are English only.
        if (errors.isEmpty()) embedOriginsError(origins)?.let { errors["origins"] = it }
        if (errors.isEmpty()) {
            try {
                SetApplicationEmbedOrigins(tenantKey, application.id, origins).execute()
            } catch (e: ValidationException) {
                errors["origins"] = UiText.error(e)
            }
        }
        val detailUrl = detailUrl(tenantKey, application.id)
        return request.htmx {
            if (errors.isEmpty()) {
                dialogRedirect(detailUrl)
            } else {
                dialogFieldErrors(
                    template = EMBED_ORIGINS_DIALOG,
                    fragmentName = "embed-origins-form",
                    formTarget = "#embed-origins-form",
                    formData = FormData(form.formData, errors),
                ) { embedOriginsModel(tenantKey, application) }
            }
            onFullPage { redirect(detailUrl) }
        }
    }

    /** What is wrong with [origins] as a list of addresses, or null. */
    private fun embedOriginsError(origins: List<String>): UiText? = if (origins.size > SetApplicationEmbedOrigins.MAX_ORIGINS) {
        UiText("ep.app.applications.embed.too-many", SetApplicationEmbedOrigins.MAX_ORIGINS)
    } else {
        origins.firstOrNull { it.length > SetApplicationEmbedOrigins.MAX_ORIGIN_LENGTH || !interactiveProperties.mayShowForms(it) }?.let { UiText("ep.app.applications.embed.not-an-origin", it) }
    }

    private fun ModelBuilder.embedOriginsModel(tenantKey: TenantKey, application: Application) {
        "tenantId" to tenantKey
        "app" to application
    }

    private fun ModelBuilder.returnUrlsModel(tenantKey: TenantKey, application: Application) {
        "tenantId" to tenantKey
        "app" to application
        "returnUrls" to returnUrls(tenantKey, application)
    }

    /** Where the application's forms may return to, and whether there is anything to set it for. */
    private fun returnUrls(tenantKey: TenantKey, application: Application): ApplicationReturnUrls {
        val toggleOn = ResolveFeatureToggles(tenantKey).query()[KnownFeatures.INTERACTIVE_GENERATION] == true
        return ApplicationReturnUrls(
            urls = application.allowedReturnUrls,
            ownOrigin = interactiveProperties.ownOrigin,
            framable = interactiveProperties.formsMayBeFramed,
            withheld = when {
                !interactiveProperties.configured -> ApplicationReturnUrls.Withheld.NO_PUBLIC_ADDRESS
                !toggleOn -> ApplicationReturnUrls.Withheld.FEATURE_OFF
                else -> null
            },
        )
    }

    /**
     * Makes the application the owner of the tenant's unattributed documents (taking them from the
     * previous owner), or stops it being their owner.
     */
    fun updateUnattributedDocuments(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        val application = application(request) ?: return ServerResponse.notFound().build()
        val owns = request.param("owns").map { it == "true" }.orElse(false)
        SetUnattributedDocumentsOwner(tenantKey, application.id, owns).execute()
        return redirect(detailUrl(tenantKey, application.id))
    }

    fun delete(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        val application = application(request) ?: return ServerResponse.notFound().build()
        DeleteApplication(tenantKey, application.id).execute()
        return redirect("/tenants/$tenantKey/applications")
    }

    fun newKeyForm(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        val application = application(request) ?: return ServerResponse.notFound().build()
        return request.htmx {
            fragment("applications/new-key", "dialog") { keyFormModel(tenantKey, application) }
            onFullPage {
                page("applications/detail") {
                    detailModel(tenantKey, application)
                    "openDialog" to NEW_KEY_DIALOG
                }
            }
        }
    }

    fun createKey(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        requirePermission(tenantKey, Permission.CREDENTIALS_MANAGE)
        val application = application(request) ?: return ServerResponse.notFound().build()

        val form = request.form {
            field("name", label = "ep.common.name") {
                required()
                maxLength(100)
            }
            field("expiresAt") {}
            // The browser's zone (local-time.js fills it), so the day typed in is that day where the person is.
            field("tz") {}
        }
        val expiry = parseExpiresAt(form["expiresAt"], form["tz"])
        val errors = form.errors.toMutableMap()
        expiry.errorOrNull()?.let { errors["expiresAt"] = it }
        if ((application.roles - grantableRoles(tenantKey)).isNotEmpty()) {
            errors["name"] = UiText("ep.app.application.acts-roles-not")
        }

        if (errors.isNotEmpty()) {
            val formData = FormData(form.formData, errors)
            return request.htmx {
                dialogFieldErrors(
                    template = "applications/new-key",
                    fragmentName = "key-form",
                    formTarget = "#create-api-key-form",
                    formData = formData,
                ) { keyFormModel(tenantKey, application) }
                onFullPage {
                    page(422, "applications/detail") {
                        detailModel(tenantKey, application)
                        "openDialog" to NEW_KEY_DIALOG
                        "formData" to formData.formData
                        "errors" to errors
                    }
                }
            }
        }

        val result = CreateApiKey(
            tenantId = tenantKey,
            name = form["name"],
            expiresAt = (expiry as ParsedExpiry.Ok).value,
            createdBy = SecurityContext.currentOrNull()?.userId,
            applicationId = application.id,
        ).execute()

        // Success is a reveal, not a redirect: the one-time plaintext key replaces the form and the
        // dialog stays open so it can be copied. The keys behind it are refreshed, so dismissing the
        // dialog any way shows the new key rather than suggesting the create failed.
        return request.htmx {
            dialogReveal(
                template = "applications/key-created",
                fragmentName = "created-reveal",
                revealTarget = "#create-api-key-form",
            ) {
                "tenantId" to tenantKey
                "app" to application
                "plaintextKey" to result.plaintextKey
                "apiKey" to result.apiKey
            }
            oob("applications/detail", "key-list") {
                keyListModel(tenantKey, application.id)
                "oob" to true
            }
            onFullPage {
                page("applications/key-created") {
                    "tenantId" to tenantKey
                    "app" to application
                    "plaintextKey" to result.plaintextKey
                    "apiKey" to result.apiKey
                }
            }
        }
    }

    fun revokeKey(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        val application = application(request) ?: return ServerResponse.notFound().build()
        val apiKeyKey = runCatching { ApiKeyKey.of(request.pathVariable("apiKeyId")) }.getOrNull()
            ?: return ServerResponse.badRequest().build()
        RevokeApiKey(tenantId = tenantKey, id = apiKeyKey, revokedBy = SecurityContext.currentOrNull()?.userId).execute()
        return request.htmx {
            fragment("applications/detail", "key-list") { keyListModel(tenantKey, application.id) }
            onFullPage { redirect(detailUrl(tenantKey, application.id)) }
        }
    }

    /** `/api-keys` predates applications; keys live on their application's page now. */
    fun legacyApiKeys(request: ServerRequest): ServerResponse = redirect("/tenants/${request.tenantId().key}/applications")

    private fun application(request: ServerRequest): Application? {
        val id = runCatching { ApplicationKey.of(request.pathVariable("applicationId")) }.getOrNull() ?: return null
        return GetApplication(request.tenantId().key, id).query()
    }

    private fun detailUrl(tenantKey: TenantKey, id: ApplicationKey) = "/tenants/$tenantKey/applications/$id"

    private fun ModelBuilder.listModel(tenantKey: TenantKey) {
        "tenantId" to tenantKey
        "applications" to ListApplications(tenantKey).query()
        "roleLabels" to roleLabels()
    }

    private fun ModelBuilder.newFormModel(tenantKey: TenantKey) {
        "tenantId" to tenantKey
        "roleOptions" to grantableRoleOptions(tenantKey)
    }

    private fun ModelBuilder.detailModel(tenantKey: TenantKey, application: Application) {
        "app" to application
        "roleLabels" to roleLabels()
        // Who owns the tenant's unattributed documents, when another application does: making
        // this one the owner takes them from it, and the page says so.
        "unattributedOwner" to ListApplications(tenantKey).query()
            .firstOrNull { it.ownsUnattributedDocuments && it.id != application.id }
        "returnUrls" to returnUrls(tenantKey, application)
        keyListModel(tenantKey, application.id)
    }

    private fun ModelBuilder.keyListModel(tenantKey: TenantKey, applicationId: ApplicationKey) {
        val application = GetApplication(tenantKey, applicationId).query()
        "tenantId" to tenantKey
        "app" to application
        "apiKeys" to ListApiKeys(tenantKey, applicationId).query().filter { it.enabled }
        "canCreateKey" to (application != null && (application.roles - grantableRoles(tenantKey)).isEmpty())
    }

    /**
     * The edit dialog's model. Its role options are those the editor may grant plus those the
     * application already has: a held role can be removed even by an editor who could not add it.
     */
    private fun ModelBuilder.editModel(tenantKey: TenantKey, application: Application, selectedRoles: Collection<String>?) {
        val offered = grantableRoles(tenantKey).map { it.name }.toSet() + application.roles.map { it.name }
        "tenantId" to tenantKey
        "app" to application
        "roleOptions" to roleOptions().filter { it.value in offered }
        "selectedRoles" to (selectedRoles ?: application.roles.map { it.name })
    }

    private fun ModelBuilder.keyFormModel(tenantKey: TenantKey, application: Application) {
        "tenantId" to tenantKey
        "app" to application
    }

    /** A selectable role on the create form: its enum name plus a human label/description. */
    data class RoleOption(
        val value: String,
        val label: UiText,
        val description: UiText,
        val defaultChecked: Boolean,
    )

    private sealed class ParsedExpiry {
        data class Ok(val value: java.time.Instant?) : ParsedExpiry()
        data class Err(val message: UiText) : ParsedExpiry()

        fun errorOrNull(): UiText? = (this as? Err)?.message
    }

    private fun parseExpiresAt(raw: String, timeZone: String): ParsedExpiry {
        if (raw.isBlank()) return ParsedExpiry.Ok(null)
        return try {
            ParsedExpiry.Ok(BrowserZone.startOfDay(LocalDate.parse(raw), timeZone))
        } catch (_: DateTimeParseException) {
            ParsedExpiry.Err(UiText("ep.app.application.expires-valid-date"))
        }
    }

    /** The roles the current user holds in [tenantKey], and so may give an application (`CreateApplication` enforces it). */
    private fun grantableRoles(tenantKey: TenantKey): Set<TenantRole> = SecurityContext.current().rolesFor(tenantKey)

    /**
     * The roles an application can be given, in the viewer's language. Order mirrors the privilege ladder.
     * Viewer is pre-checked so the narrowest scope is the default; administration is offered but never pre-selected.
     */
    private fun roleOptions(): List<RoleOption> = listOf(
        RoleOption(TenantRole.CONTENT_VIEWER.name, UiText("ep.app.application.viewer"), UiText("ep.app.application.read-only-access"), defaultChecked = true),
        RoleOption(TenantRole.CONTENT_AUTHOR.name, UiText("ep.app.application.author"), UiText("ep.app.application.create-edit-templates"), defaultChecked = false),
        RoleOption(TenantRole.DOCUMENT_GENERATOR.name, UiText("ep.app.application.generator"), UiText("ep.app.application.generate-documents-read"), defaultChecked = false),
        RoleOption(TenantRole.DOCUMENT_READER.name, UiText("ep.app.application.document-reader"), UiText("ep.app.application.read-generated-documents"), defaultChecked = false),
        RoleOption(TenantRole.CONTENT_PUBLISHER.name, UiText("ep.app.application.publisher"), UiText("ep.app.application.release-catalogs-deploy"), defaultChecked = false),
        RoleOption(TenantRole.TENANT_ADMINISTRATOR.name, UiText("ep.app.application.administrator"), UiText("ep.app.application.tenant-settings-integrations"), defaultChecked = false),
    )

    /** Role enum name to its short label. */
    private fun roleLabels(): Map<String, UiText> = roleOptions().associate { it.value to it.label }

    private fun grantableRoleOptions(tenantKey: TenantKey): List<RoleOption> {
        val grantable = grantableRoles(tenantKey).map { it.name }.toSet()
        return roleOptions().filter { it.value in grantable }
    }

    companion object {
        /** The dialogs the application page embeds when opened directly at their URL. */
        private const val NEW_KEY_DIALOG = "applications/new-key"
        private const val EDIT_DIALOG = "applications/edit"
        private const val RETURN_URLS_DIALOG = "applications/return-urls"

        /** Room for [SetApplicationReturnUrls.MAX_URLS] entries of the longest length, one per line. */
        const val MAX_RETURN_URLS_TEXT = SetApplicationReturnUrls.MAX_URLS * (SetApplicationReturnUrls.MAX_URL_LENGTH + 1)

        private const val EMBED_ORIGINS_DIALOG = "applications/embed-origins"

        /** Room for [SetApplicationEmbedOrigins.MAX_ORIGINS] entries of the longest length, one per line. */
        const val MAX_EMBED_ORIGINS_TEXT = SetApplicationEmbedOrigins.MAX_ORIGINS * (SetApplicationEmbedOrigins.MAX_ORIGIN_LENGTH + 1)
    }
}

/**
 * Where an application's interactive generation forms may send a person back to, or link to: the
 * starts of URLs it allows, and this installation's own address, which is always allowed.
 */
data class ApplicationReturnUrls(
    val urls: List<String>,
    /** This installation's origin; null when it has no public address. */
    val ownOrigin: String?,
    /** Whether this installation's forms may be in a frame at all, which takes https. */
    val framable: Boolean,
    /** Why there is nothing to set the list for; null when it can be used. */
    val withheld: Withheld?,
) {
    /** The list can be edited: the installation serves forms and the tenant has the feature on. */
    val offered: Boolean get() = withheld == null

    enum class Withheld { NO_PUBLIC_ADDRESS, FEATURE_OFF }
}
