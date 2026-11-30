// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.support.ui

import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.htmx.UiText
import app.epistola.suite.htmx.htmx
import app.epistola.suite.htmx.redirect
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.PlatformRole
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.requirePlatformRole
import app.epistola.suite.support.connection.SupportConnection
import app.epistola.suite.support.connection.SupportConnectionRegistry
import app.epistola.suite.support.connection.SupportConnectionState
import app.epistola.suite.support.connection.SupportConnections
import app.epistola.suite.support.sharing.GetSharingRestrictions
import app.epistola.suite.support.sharing.InstallationSharingView
import app.epistola.suite.support.sharing.NOT_ALLOWED
import app.epistola.suite.support.sharing.REQUIRED
import app.epistola.suite.support.sharing.SetSharingRestriction
import app.epistola.suite.support.sharing.SharingRestriction
import app.epistola.suite.support.sharing.SharingRestrictions
import app.epistola.suite.support.sharing.SharingRestrictionsResult
import app.epistola.suite.support.sharing.TenantSharingSection
import app.epistola.suite.support.sharing.TenantSharingView
import app.epistola.suite.support.sharing.field
import app.epistola.suite.tenants.queries.GetTenant
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.RouterFunction
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import org.springframework.web.servlet.function.router
import java.time.OffsetDateTime
import java.util.UUID

/** Where a tenant stands with what it shares with Epistola. */
enum class TenantSharingState {
    /** No choice of its own and no installation preset: the tenant still has to set it up. */
    NOT_SET_UP,

    /** No choice of its own: it follows the installation preset. */
    PRESET,

    /** It chose itself. */
    OWN,
}

/**
 * What a tenant shares with Epistola, for its Support page.
 *
 * @property canManage the viewer may change it ([Permission.INTEGRATIONS_MANAGE]).
 */
data class TenantSharingOverview(
    val tenantKey: TenantKey,
    val tenantName: String,
    val views: List<TenantSharingView>,
    val preset: List<InstallationSharingView>,
    val canManage: Boolean,
) {
    /** An installation preset exists: from an installation administrator or the configuration. */
    val presetSet: Boolean get() = preset.any { it.isSet }

    val state: TenantSharingState
        get() = when {
            views.any { !it.followsPreset } -> TenantSharingState.OWN
            presetSet -> TenantSharingState.PRESET
            else -> TenantSharingState.NOT_SET_UP
        }

    private val latestPreset: InstallationSharingView? get() = preset.filter { it.isSet }.maxByOrNull { it.setAt!! }

    /** The preset came from the deployment configuration, not from a person. */
    val presetFromConfiguration: Boolean get() = latestPreset?.fromConfiguration == true
    val presetBy: String? get() = latestPreset?.setBy
    val presetAt: OffsetDateTime? get() = latestPreset?.setAt

    private val latestOwn: TenantSharingView? get() = views.filter { !it.followsPreset && it.decidedAt != null }.maxByOrNull { it.decidedAt!! }
    val decidedBy: String? get() = latestOwn?.decidedBy
    val decidedAt: OffsetDateTime? get() = latestOwn?.decidedAt

    /**
     * There is nothing for this tenant to choose: every service is Required, or the installation uses
     * none that tenants share. The page says so, rather than open a wizard with no steps.
     */
    val nothingToChoose: Boolean get() = views.isEmpty()

    /** Setting it up is offered: nothing is set up yet, there is something to choose, and the viewer may do it. */
    val offersSetup: Boolean get() = state == TenantSharingState.NOT_SET_UP && canManage && !nothingToChoose

    /** Going back to the preset is offered: the tenant chose itself, a preset exists, and the viewer may change it. */
    val offersUsePreset: Boolean get() = state == TenantSharingState.OWN && presetSet && canManage
}

/**
 * What a tenant shares with one support connection other than Epistola support (ADR 0053), for its
 * Support page: the sections that connection offers, each with the tenant's choice in force.
 *
 * @property canManage the viewer may change it ([Permission.INTEGRATIONS_MANAGE]).
 */
data class TenantConnectionSharing(
    val connectionId: UUID,
    val name: String,
    val views: List<TenantSharingView>,
    val canManage: Boolean,
) {
    /** The tenant chose itself for at least one section; it can go back to the installation's setup. */
    val ownChoice: Boolean get() = views.any { !it.followsPreset }
}

/**
 * The setup wizard: an introduction, one step per [TenantSharingSection], and a review with the
 * agreement. The choices travel along as hidden fields; nothing is saved before "Finish setup".
 *
 * @property step 0 the introduction, 1..[sections] size one per section, then the review.
 * @property values the choices so far, by section key.
 * @property changing the tenant was set up already (by itself or the preset), so this changes it.
 */
data class TenantSharingWizard(
    val tenantKey: TenantKey,
    val tenantName: String,
    val sections: List<TenantSharingSection>,
    val views: List<TenantSharingView>,
    val step: Int,
    val values: Map<String, String>,
    val changing: Boolean,
    val error: UiText? = null,
) {
    val titles: List<UiText> get() = listOf(UiText("ep.support.sharing.step-about")) + sections.map { it.title } + UiText("ep.support.sharing.step-agree")
    val lastStep: Int get() = sections.size + 1
    val isIntro: Boolean get() = step == 0
    val isReview: Boolean get() = step == lastStep

    /** The section of this step; null on the introduction and the review. */
    val section: TenantSharingSection? get() = sections.getOrNull(step - 1)

    /** The view of this step's section: the reasons a choice is withheld. */
    val view: TenantSharingView? get() = section?.let { s -> views.firstOrNull { it.section.key == s.key } }

    /** The label of the choice made for [section]. */
    fun labelOf(section: TenantSharingSection): UiText = section.choices.firstOrNull { it.value == values[section.key] }?.label ?: UiText("ep.support.sharing.not-chosen")
}

/**
 * The one place a tenant sets what it shares with Epistola, on its Support page: a setup wizard
 * while nothing is set up, the installation preset while it follows one, its own choice otherwise,
 * and the installation preset on `/platform/support`. Each section applies its own choice through its
 * module's commands, which enforce who may do what.
 */
@Component
class SupportSharingHandler(
    sections: List<TenantSharingSection>,
    private val registry: SupportConnectionRegistry,
    private val connections: SupportConnections,
) {
    private val sections = sections.sortedBy { it.order }

    /** What the tenant shares; the views need [Permission.INTEGRATIONS_MANAGE] to read the consent, so others get null. */
    fun overview(tenantKey: TenantKey): TenantSharingOverview? {
        if (!canManage(tenantKey)) return null
        val tenantName = GetTenant(tenantKey).query()?.name ?: tenantKey.value
        // The connection epistola.support.* configures; with none stored, the other connections alone.
        val epistola = connections.configuredId() ?: return TenantSharingOverview(tenantKey, tenantName, emptyList(), emptyList(), canManage = true)
        val restrictions = GetSharingRestrictions(epistola).query()
        // A Required section is no tenant's choice: its Support page does not show it (ADR 0052 §5). Nor
        // is a service the installation does not use.
        val views = sections.filter { restrictions.of(it.key) != SharingRestriction.REQUIRED && it.offered(epistola) }.map { section ->
            val view = section.tenantView(tenantKey, epistola)
            if (restrictions.of(section.key) != SharingRestriction.NOT_ALLOWED) {
                view
            } else {
                view.copy(withheld = view.withheld + section.choices.filter { it.shares }.associate { it.value to SharingRestrictions.NOT_ALLOWED_REASON })
            }
        }
        return TenantSharingOverview(tenantKey, tenantName, views, installationViews(epistola, restrictions), canManage = true)
    }

    /** Every section [connectionId] offers, with its installation preset and restriction: for that connection's page. */
    fun installationViews(connectionId: UUID): List<InstallationSharingView> = installationViews(connectionId, GetSharingRestrictions(connectionId).query())

    private fun installationViews(connectionId: UUID, restrictions: SharingRestrictionsResult): List<InstallationSharingView> = sections.filter { it.offered(connectionId) }.map { it.installationView(connectionId).copy(restriction = restrictions.of(it.key)) }

    /** Every connection but the one epistola.support.* configures, which has panels of its own. */
    private fun otherConnections(): List<SupportConnection> = connections.configuredId().let { epistola -> registry.all().filter { it.id != epistola } }

    /**
     * What [tenantKey] shares with each support connection other than Epistola support that offers
     * anything; empty when none does, or when the viewer may not manage it.
     */
    fun connectionSharing(tenantKey: TenantKey): List<TenantConnectionSharing> {
        if (!canManage(tenantKey)) return emptyList()
        return otherConnections().mapNotNull { connection ->
            val restrictions = GetSharingRestrictions(connection.id).query()
            val views = sections.filter { restrictions.of(it.key) != SharingRestriction.REQUIRED && it.offered(connection.id) }.map { section ->
                val view = section.tenantView(tenantKey, connection.id)
                if (restrictions.of(section.key) != SharingRestriction.NOT_ALLOWED) {
                    view
                } else {
                    view.copy(withheld = view.withheld + section.choices.filter { it.shares }.associate { it.value to SharingRestrictions.NOT_ALLOWED_REASON })
                }
            }
            views.takeIf { it.isNotEmpty() }?.let { TenantConnectionSharing(connection.id, nameOf(connection.id), it, canManage = true) }
        }
    }

    private fun nameOf(connectionId: UUID): String = connections.find(connectionId)?.name ?: connectionId.toString()

    /**
     * Saves what the tenant shares with one support connection, as its own choice. Sharing anything is
     * agreed on the tenant's behalf (`agree=true`), as in the setup; a choice withheld now is refused.
     */
    fun saveConnectionSharing(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        val connectionId = connectionIdOf(request) ?: return ServerResponse.badRequest().build()
        val sharing = connectionSharing(tenantKey).firstOrNull { it.connectionId == connectionId } ?: return sharingPanel(request, null)
        val form = request.params()
        val chosen = sharing.views.mapNotNull { v -> form.field("${v.section.key}.choice")?.takeIf { c -> v.section.choices.any { it.value == c } }?.let { v to it } }
        chosen.firstNotNullOfOrNull { (v, c) -> v.withheld[c] }?.let { return sharingPanel(request, null, connectionError = connectionId to it) }
        val shares = chosen.any { (v, c) -> v.section.choices.any { it.value == c && it.shares } }
        if (shares && form.field("agree") != "true") {
            return sharingPanel(request, null, connectionError = connectionId to UiText("ep.support.sharing.tick-agree-tenant", sharing.name))
        }
        chosen.forEach { (v, c) -> v.section.applyOwn(tenantKey, c, connectionId) }
        return sharingPanel(request, UiText("ep.support.sharing.saved-with", sharing.name))
    }

    /** The tenant drops its own choices for one support connection and follows the installation's preset there. */
    fun useConnectionPreset(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        val connectionId = connectionIdOf(request) ?: return ServerResponse.badRequest().build()
        val sharing = connectionSharing(tenantKey).firstOrNull { it.connectionId == connectionId } ?: return sharingPanel(request, null)
        sharing.views.forEach { it.section.followPreset(tenantKey, connectionId) }
        return sharingPanel(request, UiText("ep.support.sharing.uses-setup-for", sharing.name))
    }

    /** Epistola support's connection is off: the panel shows the other connections alone. */
    private fun epistolaOff(): Boolean = connections.configuredId()?.let { registry.find(it) }?.status()?.state.let { it == null || it == SupportConnectionState.Disabled }

    private fun connectionIdOf(request: ServerRequest): UUID? = runCatching { UUID.fromString(request.pathVariable("connectionId")) }.getOrNull()

    /** The wizard's first step for [overview]: empty while nothing is set up, the choices in force when changing. */
    fun startWizard(overview: TenantSharingOverview): TenantSharingWizard = TenantSharingWizard(
        tenantKey = overview.tenantKey,
        tenantName = overview.tenantName,
        sections = overview.views.map { it.section },
        views = overview.views,
        step = 0,
        values = if (overview.state == TenantSharingState.NOT_SET_UP) emptyMap() else overview.views.associate { it.section.key to it.value },
        changing = overview.state != TenantSharingState.NOT_SET_UP,
    )

    /** The sharing panel alone, for "Cancel". */
    fun panel(request: ServerRequest): ServerResponse = sharingPanel(request, null)

    /** Opens the wizard, with the choices in force filled in. */
    fun setup(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        val overview = overview(tenantKey) ?: return sharingPanel(request, null)
        return wizardPanel(request, startWizard(overview))
    }

    /** Moves the wizard on or back, or finishes it: saves every choice as the tenant's own. */
    fun step(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        val overview = overview(tenantKey) ?: return sharingPanel(request, null)
        val form = request.params()
        val start = startWizard(overview)
        val values = start.sections.mapNotNull { s -> form.field("${s.key}.choice")?.takeIf { v -> s.choices.any { it.value == v } }?.let { s.key to it } }.toMap()
        val step = (form.field("step")?.toIntOrNull() ?: 0).coerceIn(0, start.lastStep)
        val wizard = start.copy(step = step, values = values, changing = form.field("changing") == "true")
        return when (form.field("action")) {
            "back" -> wizardPanel(request, wizard.copy(step = (step - 1).coerceAtLeast(0)))

            "finish" -> finish(request, wizard, form.field("agree") == "true")

            else -> {
                val section = wizard.section
                val value = section?.let { values[it.key] }
                when {
                    section != null && value == null -> wizardPanel(request, wizard.copy(error = UiText("ep.support.sharing.choose-option")))
                    section != null && value in wizard.view!!.withheld -> wizardPanel(request, wizard.copy(error = wizard.view!!.withheld[value]))
                    else -> wizardPanel(request, wizard.copy(step = (step + 1).coerceAtMost(wizard.lastStep)))
                }
            }
        }
    }

    private fun finish(request: ServerRequest, wizard: TenantSharingWizard, agreed: Boolean): ServerResponse {
        val missing = wizard.sections.firstOrNull { wizard.values[it.key] == null }
        if (missing != null) return wizardPanel(request, wizard.copy(step = wizard.sections.indexOf(missing) + 1, error = UiText("ep.support.sharing.choose-option")))
        // Withheld since the step was taken (Not allowed meanwhile): said in the wizard, before anything is saved.
        val withheld = wizard.sections.firstNotNullOfOrNull { s -> wizard.views.firstOrNull { it.section.key == s.key }?.withheld?.get(wizard.values.getValue(s.key))?.let { s to it } }
        if (withheld != null) return wizardPanel(request, wizard.copy(step = wizard.sections.indexOf(withheld.first) + 1, error = withheld.second))
        if (!agreed) return wizardPanel(request, wizard.copy(step = wizard.lastStep, error = UiText("ep.support.sharing.tick-agree-finish", wizard.tenantName)))
        val epistola = connections.configuredId() ?: return sharingPanel(request, UiText("ep.support.sharing.nothing-saved"))
        wizard.sections.forEach { it.applyOwn(wizard.tenantKey, wizard.values.getValue(it.key), epistola) }
        return sharingPanel(request, if (wizard.changing) UiText("ep.support.sharing.saved-changes") else UiText("ep.support.sharing.saved-new", wizard.tenantName))
    }

    /** The tenant drops its own choices and follows the installation preset again. */
    fun usePreset(request: ServerRequest): ServerResponse {
        val tenantKey = request.tenantId().key
        connections.configuredId()?.let { epistola -> sections.forEach { it.followPreset(tenantKey, epistola) } }
        return sharingPanel(request, UiText("ep.support.sharing.uses-setup"))
    }

    /** A connection's setup for every tenant as a summary: what its page shows, and where Cancel returns to. */
    fun installationPanel(request: ServerRequest): ServerResponse {
        requirePlatformRole(PlatformRole.INSTALLATION_ADMINISTRATOR)
        val connectionId = knownConnection(request) ?: return ServerResponse.notFound().build()
        return defaultsPanel(request, connectionId, editing = false)
    }

    /** A connection's setup for every tenant as a form, with the current preset chosen. */
    fun editInstallation(request: ServerRequest): ServerResponse {
        requirePlatformRole(PlatformRole.INSTALLATION_ADMINISTRATOR)
        val connectionId = knownConnection(request) ?: return ServerResponse.notFound().build()
        return defaultsPanel(request, connectionId, editing = true)
    }

    private fun knownConnection(request: ServerRequest): UUID? = connectionIdOf(request)?.takeIf { connections.find(it) != null }

    /**
     * Saves the installation preset; applied at once to every tenant without a choice of its own. A
     * preset that shares anything is agreed on those tenants' behalf (`agree=true`), as a tenant agrees
     * in its own setup; without it nothing is saved and the form says so.
     */
    fun saveInstallation(request: ServerRequest): ServerResponse {
        requirePlatformRole(PlatformRole.INSTALLATION_ADMINISTRATOR)
        val connectionId = knownConnection(request) ?: return ServerResponse.notFound().build()
        val form = request.params()
        val offered = sections.filter { it.offered(connectionId) }
        val chosen = offered.associate { it.key to form.field("${it.key}.default").orEmpty() }
        val shares = offered.any { section -> chosen[section.key] == REQUIRED || section.choices.any { it.value == chosen[section.key] && it.shares } }
        if (shares && form.field("agree") != "true") {
            return defaultsPanel(request, connectionId, editing = true, chosen = chosen, error = UiText("ep.support.sharing.agree-installation"))
        }
        // A choice the form withholds (it was disabled, or became unavailable after the form opened) is refused with its reason.
        installationViews(connectionId).firstNotNullOfOrNull { view -> view.withheld[chosen[view.section.key]] }?.let { reason ->
            return defaultsPanel(request, connectionId, editing = true, chosen = chosen, error = reason)
        }
        val notices = applyPreset(chosen, form, connectionId, offered)
        return defaultsPanel(request, connectionId, editing = false, notice = if (notices.isEmpty()) UiText("ep.support.sharing.nothing-changed") else UiText("ep.support.sharing.saved-notices", UiText.list(notices, " ")))
    }

    /** Applies the [chosen] preset and restrictions of every section for [connectionId]; what changed, one notice per section. */
    private fun applyPreset(chosen: Map<String, String>, form: Map<String, List<String>>, connectionId: UUID, among: List<TenantSharingSection> = sections): List<UiText> {
        val restrictions = GetSharingRestrictions(connectionId).query()
        return among.mapNotNull { section ->
            val current = restrictions.of(section.key)
            val wanted = when (chosen[section.key]) {
                NOT_ALLOWED -> SharingRestriction.NOT_ALLOWED
                REQUIRED -> SharingRestriction.REQUIRED.takeIf { section.offersRequired }
                else -> null
            }
            when {
                wanted != null && wanted == current -> null

                wanted == SharingRestriction.NOT_ALLOWED -> {
                    SetSharingRestriction(section.key, wanted, connectionId).execute()
                    UiText("ep.support.sharing.preset-not-allowed", section.title)
                }

                wanted == SharingRestriction.REQUIRED -> {
                    SetSharingRestriction(section.key, wanted, connectionId).execute()
                    UiText("ep.support.sharing.preset-required", section.title)
                }

                else -> {
                    if (current != null) SetSharingRestriction(section.key, null, connectionId).execute()
                    section.saveInstallation(form, connectionId) ?: if (current != null) UiText("ep.support.sharing.preset-choice-again", section.title) else null
                }
            }
        }
    }

    private fun defaultsPanel(request: ServerRequest, connectionId: UUID, editing: Boolean, chosen: Map<String, String> = emptyMap(), notice: UiText? = null, error: UiText? = null): ServerResponse = request.htmx {
        fragment("support/platform", "defaults") {
            "connectionId" to connectionId
            "defaults" to installationViews(connectionId)
            "defaultsEditing" to editing
            "defaultsChosen" to chosen
            "defaultsNotice" to notice
            "defaultsError" to error
        }
        onFullPage { redirect("/platform/support/connections/$connectionId") }
    }

    private fun sharingPanel(request: ServerRequest, notice: UiText?, connectionError: Pair<UUID, UiText>? = null): ServerResponse {
        val tenantKey = request.tenantId().key
        val overview = overview(tenantKey)
        return request.htmx {
            fragment("support/overview", "sharing") {
                "tenantId" to tenantKey
                "sharing" to overview
                "wizard" to overview?.takeIf { it.offersSetup }?.let { startWizard(it) }
                "sharingNotice" to notice
                "connectionSharing" to connectionSharing(tenantKey)
                "epistolaOff" to epistolaOff()
                "connectionErrorId" to connectionError?.first
                "connectionError" to connectionError?.second
            }
            onFullPage { redirect("/tenants/${tenantKey.value}/support") }
        }
    }

    private fun wizardPanel(request: ServerRequest, wizard: TenantSharingWizard): ServerResponse {
        val tenantKey = request.tenantId().key
        return request.htmx {
            fragment("support/overview", "sharing") {
                "tenantId" to tenantKey
                "sharing" to overview(tenantKey)
                "wizard" to wizard
                "sharingNotice" to null
                "connectionSharing" to connectionSharing(tenantKey)
                "epistolaOff" to epistolaOff()
            }
            onFullPage { redirect("/tenants/${tenantKey.value}/support") }
        }
    }

    private fun canManage(tenantKey: TenantKey): Boolean = SecurityContext.current().hasPermission(tenantKey, Permission.INTEGRATIONS_MANAGE)
}

@Configuration
class SupportSharingRoutes(private val handler: SupportSharingHandler) {
    @Bean
    fun supportSharingRouterFunction(): RouterFunction<ServerResponse> = router {
        "/tenants/{tenantId}/support".nest {
            GET("/sharing", handler::panel)
            GET("/setup", handler::setup)
            POST("/setup", handler::step)
            POST("/use-preset", handler::usePreset)
            POST("/connections/{connectionId}/sharing", handler::saveConnectionSharing)
            POST("/connections/{connectionId}/use-preset", handler::useConnectionPreset)
        }
        GET("/platform/support/connections/{connectionId}/defaults", handler::installationPanel)
        GET("/platform/support/connections/{connectionId}/defaults/edit", handler::editInstallation)
        POST("/platform/support/connections/{connectionId}/defaults", handler::saveInstallation)
    }
}
