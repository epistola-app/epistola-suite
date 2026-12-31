// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.features

import app.epistola.suite.common.ids.FeatureKey
import app.epistola.suite.i18n.ShownOnScreen

object KnownFeatures {
    val SUPPORT_REQUESTS = FeatureKey.of("support-requests")

    /**
     * Quality checks — the findings ledger, its report, and the editor panel.
     *
     * Deliberately named `quality`, not `support-quality`: this is **not** a support-tier feature.
     * The ledger and its in-process check sources work with the support connection off.
     *
     * A later transport for findings gets its own separate key rather than reclassifying this
     * one — renaming a feature key is a migration (see
     * `V20260618204750__core_rename_compatibility_check_feature_key.sql`).
     */
    val QUALITY = FeatureKey.of("quality")
    val AI_CHAT = FeatureKey.of("ai-chat")
    val RESOURCE_RELOCATION = FeatureKey.of("resource-relocation")
    val CATALOG_PUBLISHING = FeatureKey.of("catalog-publishing")

    /**
     * Browsing Epistola Exchange and installing catalogs from it.
     *
     * Its own key rather than a second meaning for [CATALOG_PUBLISHING]. The two directions are
     * different conversations — publishing sends this tenant's content out; installing brings a
     * third party's content in, through the schema migrator and into templates people generate
     * from — and an operator can reasonably want one without the other. Sharing a key would also
     * mean that switching off publishing silently stopped upgrade checks for catalogs already
     * installed, which is the opposite of harmless.
     */
    val CATALOG_INSTALLING = FeatureKey.of("catalog-installing")

    /**
     * Interactive generation (contract ADR 0011): a generation request may ask a person to complete
     * its data in a form before it renders. Off, the request's `interactive` is ignored exactly as a
     * server that predates it would, which callers detect by the missing echo. Also needs
     * `epistola.generation.interactive.public-base-url`, without which it stays off.
     */
    val INTERACTIVE_GENERATION = FeatureKey.of("interactive-generation")

    /**
     * Standard texts (docs/standard-texts.md, ADR 0059): texts in a catalog, written against a data
     * type with wording per language, that a template offers for its rich-text fields. Off, the texts
     * pages, the text options call and the generation form's text picker are gone; rich text with
     * placeholders that arrives as data is still filled in, because the data contract allows it.
     */
    val STANDARD_TEXTS = FeatureKey.of("standard-texts")

    /**
     * Editor walkthrough — a guided, driver.js-driven tour of the template editor.
     *
     * A purely client-side onboarding aid: no server component, and toggle-only like [QUALITY].
     * The resolved toggle is threaded into the editor bundle as an `EditorFeatureFlags` flag.
     */
    val EDITOR_WALKTHROUGH = FeatureKey.of("editor-walkthrough")

    val all: List<FeatureKey> = listOf(
        SUPPORT_REQUESTS,
        QUALITY,
        AI_CHAT,
        EDITOR_WALKTHROUGH,
        RESOURCE_RELOCATION,
        CATALOG_PUBLISHING,
        CATALOG_INSTALLING,
        INTERACTIVE_GENERATION,
        STANDARD_TEXTS,
    )

    /**
     * Release maturity of a feature. [STABLE] shows no marker; [BETA]/[ALPHA] render a badge in the
     * nav, on the feature page, and in the admin Features list.
     *
     * [label] is the user-facing text and [badgeClass] the design-system CSS class (both null for
     * stable, so the UI renders nothing). A non-stable stage MUST have a matching `.badge-*` rule in
     * `modules/design-system/components.css` — `FeatureStageTest` guards that the enum and CSS agree
     * so a new stage can't ship as an unstyled badge.
     */
    @ShownOnScreen
    enum class FeatureStage(val label: String?, val badgeClass: String?) {
        STABLE(null, null),
        BETA("Beta", "badge-beta"),
        ALPHA("Alpha", "badge-alpha"),
    }

    /** Display metadata for a feature, shown wherever the feature surfaces in the UI. */
    data class FeatureMetadata(
        val title: String,
        val description: String,
        val stage: FeatureStage = FeatureStage.STABLE,
        /** Message keys of [title] and [description] in the `core` bundle, so a screen can show them translated. */
        val titleKey: String? = null,
        val descriptionKey: String? = null,
    )

    val metadata: Map<FeatureKey, FeatureMetadata> = mapOf(
        SUPPORT_REQUESTS to FeatureMetadata(
            "Support requests",
            // True with and without the support connection: requests are always kept here, and only sent on with it.
            "Lets people send a support request from any page, under Support → Support requests. It is kept in this installation, " +
                "and sent to Epistola when the installation is connected to Epistola support and the tenant shares it.",
            titleKey = "ep.core.features.support-requests.title",
            descriptionKey = "ep.core.features.support-requests.description",
        ),
        QUALITY to FeatureMetadata(
            "Quality",
            "Enables quality checks — a ledger of findings about templates, surfaced in a report and " +
                "in the template editor. Findings come from checks run on every save and from reviewers. " +
                "Checks read templates only: never generated documents, and never example values. Providers " +
                "that send text elsewhere, such as LanguageTool, are switched on in the quality settings.",
            stage = FeatureStage.ALPHA,
            titleKey = "ep.core.features.quality.title",
            descriptionKey = "ep.core.features.quality.description",
        ),
        AI_CHAT to FeatureMetadata(
            "AI Chat",
            "Enables the alpha AI chat panel in the template editor. The current panel is an " +
                "experimental editor assistant surface and is hidden by default.",
            stage = FeatureStage.ALPHA,
            titleKey = "ep.core.features.ai-chat.title",
            descriptionKey = "ep.core.features.ai-chat.description",
        ),
        EDITOR_WALKTHROUGH to FeatureMetadata(
            "Editor walkthrough",
            "Enables a guided, in-editor tour of the template editor for people opening it for the " +
                "first time. Purely a client-side onboarding aid — no data is read or sent.",
            stage = FeatureStage.ALPHA,
            titleKey = "ep.core.features.editor-walkthrough.title",
            descriptionKey = "ep.core.features.editor-walkthrough.description",
        ),
        RESOURCE_RELOCATION to FeatureMetadata(
            "Resource relocation",
            "Organise catalogs: rename a resource, move it to another catalog, or gather resources in a " +
                "new shared catalog, with everything that uses it updated in the draft you work in. The " +
                "preview says what each catalog's next release becomes. Releases keep the address they " +
                "were cut with; an image can be moved but not renamed, because its key is a generated identifier.",
            titleKey = "ep.core.features.resource-relocation.title",
            descriptionKey = "ep.core.features.resource-relocation.description",
        ),
        CATALOG_PUBLISHING to FeatureMetadata(
            "Catalog publishing",
            "Enables publishing authored catalog releases from Suite to Epistola Exchange.",
            stage = FeatureStage.ALPHA,
            titleKey = "ep.core.features.catalog-publishing.title",
            descriptionKey = "ep.core.features.catalog-publishing.description",
        ),
        CATALOG_INSTALLING to FeatureMetadata(
            "Catalog installing",
            "Enables browsing Epistola Exchange and installing catalogs published there. Installed " +
                "catalogs are read-only mirrors and are checked for newer releases in the background.",
            stage = FeatureStage.ALPHA,
            titleKey = "ep.core.features.catalog-installing.title",
            descriptionKey = "ep.core.features.catalog-installing.description",
        ),
        INTERACTIVE_GENERATION to FeatureMetadata(
            "Interactive generation",
            "Lets a calling system ask a person to complete a document's data in a form before it is generated, " +
                "and lets authors try that form from the template page. The form is reachable by its link alone, " +
                "without signing in, until it is submitted, cancelled or expires.",
            stage = FeatureStage.ALPHA,
            titleKey = "ep.core.features.interactive-generation.title",
            descriptionKey = "ep.core.features.interactive-generation.description",
        ),
        STANDARD_TEXTS to FeatureMetadata(
            "Standard texts",
            "Lets authors write texts once in a catalog and offer them in a template's rich-text fields, with " +
                "values the template defines. Calling systems and the generation form let a person pick a text, " +
                "edit it and send it as the document's data.",
            stage = FeatureStage.ALPHA,
            titleKey = "ep.core.features.standard-texts.title",
            descriptionKey = "ep.core.features.standard-texts.description",
        ),
    )

    fun metadataFor(key: FeatureKey): FeatureMetadata? = metadata[key]

    fun stageOf(key: FeatureKey): FeatureStage = metadata[key]?.stage ?: FeatureStage.STABLE
}
