// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.features.queries.GetFeatureToggles
import app.epistola.suite.htmx.page
import app.epistola.suite.htmx.redirect
import app.epistola.suite.htmx.tenantId
import app.epistola.suite.i18n.Translator
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse

@Component
class FeatureHandler(
    private val translator: Translator,
) {
    // TODO: Add explicit TENANT_SETTINGS permission check before rendering, to show a proper "not authorized" page instead of a mediator 403 error on direct URL access
    fun featureToggles(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()
        val toggles = GetFeatureToggles(tenantId.key).query()

        val features = toggles.map { (key, enabled) ->
            val md = KnownFeatures.metadataFor(key)
            mapOf(
                "key" to key.value,
                "title" to (md?.let { translator.tOrDefault(it.titleKey, it.title) } ?: key.value),
                "enabled" to enabled,
                "description" to (md?.let { translator.tOrDefault(it.descriptionKey, it.description) } ?: ""),
                "stage" to (md?.stage ?: KnownFeatures.FeatureStage.STABLE),
            )
        }

        return ServerResponse.ok().page("features") {
            "pageTitle" to translator.t("ep.app.tenants.features-page-title")
            "tenantId" to tenantId.key
            "activeNavSection" to "features"
            "features" to features
        }
    }

    fun saveFeatureToggles(request: ServerRequest): ServerResponse {
        val tenantId = request.tenantId()

        KnownFeatures.all.forEach { featureKey ->
            val enabled = request.param(featureKey.value).isPresent
            SaveFeatureToggle(
                tenantKey = tenantId.key,
                featureKey = featureKey,
                enabled = enabled,
            ).execute()
        }

        return redirect("/tenants/${tenantId.key}/features?saved=true")
    }
}
