// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.features

import app.epistola.suite.common.ids.FeatureKey
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Global default state for feature toggles with no tenant override. Feedback is freely usable
 * locally, so it defaults **on** here regardless of the support tier.
 */
@ConfigurationProperties(prefix = "epistola.features")
data class FeatureDefaults(
    val supportRequests: Boolean = true,
    /**
     * Quality checks. Like feedback this is **not** hub-gated — the ledger, its in-process sources,
     * and the report all work with the support tier off. Off while the feature is
     * ALPHA; stated explicitly rather than riding the `else` branch below, so enabling it later is a
     * deliberate edit and not a silent change of meaning.
     */
    val quality: Boolean = false,
    /**
     * AI chat in the template editor. This is an editor-only alpha surface for now, using the same
     * toggle-only model as quality: no support-tier entitlement and no hub-only default. Off by
     * default until the assistant surface is production-ready.
     */
    val aiChat: Boolean = false,
    /**
     * Editor walkthrough. Not hub-gated (purely client-side onboarding), so its default lives here
     * rather than following `epistola.support.enabled`. On: it helps exactly the people who would
     * never find the switch, and it never starts by itself (a first visit only points at the Guide
     * button, once).
     */
    val editorWalkthrough: Boolean = true,
    /** Organising catalogs: renaming and moving resources (ADR 0042). Stable, so on. */
    val resourceRelocation: Boolean = true,
    /** Publishing catalog releases to Exchange. Off while the feature is ALPHA. */
    val catalogPublishing: Boolean = false,
    /** Browsing Exchange and installing catalogs from it. Off while the feature is ALPHA. */
    val catalogInstalling: Boolean = false,
    /** Interactive generation (contract ADR 0011). Off while the feature is ALPHA. */
    val interactiveGeneration: Boolean = false,
    /** Standard texts. Off while the feature is ALPHA. */
    val standardTexts: Boolean = false,
) {
    fun isEnabled(featureKey: FeatureKey): Boolean = when (featureKey) {
        KnownFeatures.SUPPORT_REQUESTS -> supportRequests
        KnownFeatures.QUALITY -> quality
        KnownFeatures.AI_CHAT -> aiChat
        KnownFeatures.EDITOR_WALKTHROUGH -> editorWalkthrough
        KnownFeatures.RESOURCE_RELOCATION -> resourceRelocation
        KnownFeatures.CATALOG_PUBLISHING -> catalogPublishing
        KnownFeatures.CATALOG_INSTALLING -> catalogInstalling
        KnownFeatures.INTERACTIVE_GENERATION -> interactiveGeneration
        KnownFeatures.STANDARD_TEXTS -> standardTexts
        else -> false
    }
}
