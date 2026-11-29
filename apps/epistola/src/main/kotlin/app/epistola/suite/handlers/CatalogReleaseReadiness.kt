// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.catalog.dependencies.CatalogBorrowing
import app.epistola.suite.catalog.dependencies.CatalogDependencyDeclaration
import app.epistola.suite.catalog.dependencies.GetCatalogBorrowing
import app.epistola.suite.catalog.namespaces.CatalogNamespaceHolding
import app.epistola.suite.catalog.namespaces.GetCatalogNamespaceHolding
import app.epistola.suite.catalog.queries.CatalogResourceChange
import app.epistola.suite.catalog.queries.CatalogResourceChanges
import app.epistola.suite.catalog.queries.CatalogResourceState
import app.epistola.suite.catalog.queries.CatalogSettingChange
import app.epistola.suite.catalog.queries.DependencyLock
import app.epistola.suite.catalog.queries.GetCatalogResourceChanges
import app.epistola.suite.catalog.queries.ListCatalogDependencies
import app.epistola.suite.catalog.releases.AssessDraftNumber
import app.epistola.suite.catalog.releases.CatalogRelease
import app.epistola.suite.catalog.releases.ChangeKind
import app.epistola.suite.catalog.releases.DraftNumberAssessment
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.i18n.Translator
import app.epistola.suite.mediator.query
import app.epistola.suite.security.Permission
import app.epistola.suite.security.SecurityContext

/**
 * Where the next release of a catalog that can be changed here stands, and which of its actions to offer: the draft's
 * number, what changed since the last release and whether each change is ready, and the declared
 * dependencies the release is cut with. It is about the draft the page works in, [drafts]`.chosen`;
 * only the next version is published (contract ADR 0002, amendment 2), so parallel work shows what
 * changed in it but offers no publishing.
 *
 * Built for one catalog's page (it builds the working copy once, like [GetCatalogResourceChanges]);
 * the release dialog and the catalog page both gate on the names below, so the two cannot disagree.
 *
 * @property mayRelease the viewer holds `CATALOG_RELEASE`, which releasing a draft needs.
 * @property mayEditDraft the viewer holds `TEMPLATE_EDIT`, which editing or resolving a draft's
 *   dependencies needs (contract `updateCatalogDependencies`).
 * @property mayMarkReady the viewer holds `TEMPLATE_EDIT`, which marking resources ready needs.
 */
data class CatalogReleaseReadiness(
    val catalogKey: CatalogKey,
    /** The draft the page works in; null for a catalog with no open draft. */
    val draft: CatalogRelease?,
    /** Which draft this is, its siblings, and what may be done to them. */
    val drafts: CatalogDraftBar,
    val changes: CatalogResourceChanges,
    val dependencies: List<CatalogDependencyDeclaration>,
    val mayRelease: Boolean,
    val mayEditDraft: Boolean,
    val mayMarkReady: Boolean,
    /** The number the next version would be published as, and why; null for parallel work and without a draft. */
    val numbering: DraftNumberAssessment? = null,
    /** What the draft takes from other catalogs, and whether each is declared. */
    val borrowing: CatalogBorrowing = CatalogBorrowing(emptyList(), emptyList()),
    /** Whether the tenant holds the catalog's namespace, which releasing needs (ADR 0034, section 2); null when not read. */
    val namespaceHolding: CatalogNamespaceHolding? = null,
    /** The viewer's language for the sentences this model builds; English where nobody passes one (tests). */
    val translator: Translator = EnglishTexts.translator,
) {
    /**
     * Why this tenant cannot release the catalog: it does not hold its namespace. In words, naming who
     * can change that; null when it does, or the catalog is under local.
     */
    val namespaceRefusal: String? get() = namespaceHolding?.refusal

    /**
     * Catalogs used here but not declared, which releasing refuses: using a resource declares its
     * catalog, so only a catalog the tenant lacks, or one left undeclared by an upgrade, is here.
     */
    val blockingBorrowed: List<app.epistola.suite.catalog.dependencies.BorrowedCatalog> get() = borrowing.undeclared

    /** Catalogs whose drafts this one builds on and publishing publishes first. */
    val publishedAlong: List<app.epistola.suite.catalog.dependencies.BorrowedCatalog> get() = borrowing.publishedAlong

    /** There is a draft to show changes for and declare dependencies in. */
    val hasDraft: Boolean get() = draft != null

    /** There is a draft to publish: any draft is released on its own (contract ADR 0002). */
    val publishable: Boolean get() = draft != null

    /** The changed resources not marked ready; releasing refuses while there is one. */
    val notReady: List<CatalogResourceChange> get() = changes.notReady

    /**
     * The changed resources a merge wrote as merged content, neither side's, that nobody has marked
     * ready since: the page badges each and the publish dialog names them, so publishing them (which
     * marks them ready) is a deliberate act.
     */
    val mergedForReview: List<CatalogResourceChange> get() = changes.mergedForReview

    /** Every resource that differs from the last release, in manifest order. */
    val changed: List<CatalogResourceChange> get() = changes.resources.filter { it.state != CatalogResourceState.RELEASED }

    /**
     * What differs beside the resources (ADR 0034): a dependency added, removed or locked to another
     * release, the default theme, the presets, the license. Each is content of the release, and none
     * needs a ready mark.
     */
    val settingChanges: List<CatalogSettingChange> get() = changes.settings

    /** How many changes there are to publish: the resources and the catalog settings that differ. */
    val changeCount: Int get() = changed.size + settingChanges.size

    /**
     * The declarations releasing cannot resolve (`CATALOG_DEPENDENCY_UNRESOLVED`): ones that pin no
     * release and name no draft, of a catalog with neither a release to pin nor a draft to publish
     * along. One declared by name (as the 2.0 upgrade declares what a 1.x catalog used) is pinned to
     * its catalog's highest release when this is released, or names its next version, which is
     * published along ([borrowing]); a pin that stopped holding is caught by the release itself.
     */
    val unresolvedDependencies: List<CatalogDependencyDeclaration>
        get() = dependencies.filter { declaration ->
            !declaration.pinned && !declaration.namesDraft &&
                borrowing.catalogs.none { it.alias == declaration.alias && (it.latest != null || it.draftId != null) }
        }

    /**
     * Whether to offer Release: the viewer may release, and nothing blocks it. When the viewer may
     * but something blocks it, [releaseBlocked] says so and the page names what, instead of offering
     * a release that would be refused.
     */
    val offerRelease: Boolean get() = mayRelease && publishable && notReady.isEmpty() && unresolvedDependencies.isEmpty() && namespaceRefusal == null

    /** The viewer may release, but a resource is not ready or a dependency is unresolved. */
    val releaseBlocked: Boolean get() = mayRelease && publishable && !offerRelease

    // ---- Publish, as people see it (docs/catalog-workspace-navigation.md, "Simple model") ----

    /**
     * Nothing differs from the last published version, so there is nothing to publish. A catalog
     * never published always has something: its first version.
     */
    val nothingToPublish: Boolean
        get() = hasDraft && drafts.releases.isNotEmpty() && !changes.hasUnreleasedChanges && publishedAlong.isEmpty()

    /**
     * Nothing in this catalog itself changed, but a catalog it uses did, in a way publishing would
     * take over (published along): publishing is how that change reaches what is live.
     */
    val onlyOthersChanged: Boolean get() = !nothingToPublish && changeCount == 0 && publishedAlong.isNotEmpty()

    /**
     * A catalog never published with no resource added to it yet. Publishing is still offered (its first
     * version), so the page says why there is nothing to list instead of showing a blank card. What
     * a new catalog starts with (the system catalog declared, the house theme) are settings, not
     * something added: they are listed below it, and do not hide it.
     */
    val nothingAddedYet: Boolean
        get() = hasDraft && drafts.releases.isEmpty() && changed.isEmpty() && publishedAlong.isEmpty()

    /**
     * The number this is published as, picked for the person from what changed since the latest
     * release (fixes a patch, additions a minor, breaking changes a major): a draft has no number until
     * it is published.
     */
    val publishVersion: String? get() = numbering?.suggested?.takeIf { publishable }

    /** What the changes mean for whatever is connected to the catalog; null when there is nothing to compare with. */
    val impact: ChangeKind? get() = numbering?.needs

    /**
     * Why the impact is what it is, breaking first, with each resource named as people know it:
     * `Code list Languages: entry 'nl' removed` rather than the evaluator's `codeList 'languages': …`.
     */
    val impactReasons: List<String>
        get() = numbering?.reasons.orEmpty().map { reason ->
            val match = REASON.matchEntire(reason) ?: return@map reason
            val (type, key, text) = match.destructured
            val name = changes.resources.firstOrNull { it.type == type && it.slug == key }?.name ?: key
            "${typeLabel(type, translator)} $name: $text"
        }

    /** Ready marks are set as part of publishing: the viewer may set them, so they are no reason to stop. */
    val marksReadyOnPublish: Boolean get() = notReady.isNotEmpty() && mayMarkReady

    /**
     * Whether to offer Publish: the viewer may, there is something to publish, and nothing blocks it
     * that publishing cannot do itself. Unready changes do not block someone who may mark them.
     */
    val offerPublish: Boolean
        get() = mayRelease &&
            publishable &&
            !nothingToPublish &&
            unresolvedDependencies.isEmpty() &&
            (notReady.isEmpty() || mayMarkReady) &&
            blockingBorrowed.isEmpty() &&
            namespaceRefusal == null

    /** The viewer may publish and there is something to, but a dependency (or an unready change they may not mark) stops it. */
    val publishBlocked: Boolean get() = mayRelease && publishable && !nothingToPublish && !offerPublish

    /** The changed resources, then the catalog settings that changed, with a readable kind, for the "what changes" list. */
    val changedForPeople: List<PublishedChange>
        get() = changed.map { PublishedChange(typeLabel(it.type, translator), it.name ?: it.slug, it.state, it.mergedForReview, typeKey = it.type) } + settingChangesForPeople

    /** [settingChanges] in words: `Shared (Dependency) — locked to v1.0.0`, `Default theme (Catalog setting)`. */
    val settingChangesForPeople: List<PublishedChange>
        get() = settingChanges.map { PublishedChange(typeLabel(it.type, translator), it.name, it.state, detail = detailOf(it, translator), entry = it.entry, typeKey = it.type) }

    /** A resource type as people say it, for templates. */
    fun labelOf(type: String): String = typeLabel(type, translator)

    /** [changedForPeople] by kind, for the publish dialog's grouped list: "Templates (13)", "Themes (3)". */
    val changesByKind: List<ChangeGroup> get() = groupByKind(changedForPeople, translator)

    /** How many changes and of which sort, for the publish dialog's summary: "16 changes: 13 added, 3 changed". */
    val changeSummary: String? get() = summarize(changedForPeople, translator)

    /** One kind of change in the grouped list, headed by its plural. */
    data class ChangeGroup(val heading: String, val changes: List<PublishedChange>)

    /** The [changedForPeople] a merge wrote as merged content, for "these were merged, review them". */
    val mergedForPeople: List<PublishedChange> get() = changedForPeople.filter { it.mergedForReview }

    /**
     * One line of "what changes": the kind of resource in words, its name, how it changed, and
     * whether it is merged content awaiting review ([mergedForReview]). A catalog setting carries its
     * entry (`catalogDependency/shared`) and, for a dependency, what it is locked to now ([detail]).
     */
    data class PublishedChange(
        val kind: String,
        val name: String,
        val state: CatalogResourceState,
        val mergedForReview: Boolean = false,
        val detail: String? = null,
        val entry: String? = null,
        /** The resource type as stored (`theme`), which names the plural of [kind] in a heading. */
        val typeKey: String = "",
    )

    /** Whether to offer "Mark all ready": the viewer may mark, and a changed resource is not ready. */
    val offerMarkAllReady: Boolean get() = mayMarkReady && hasDraft && notReady.isNotEmpty()

    /** Whether to offer "Resolve to latest": the viewer may, and there is a declaration to move. */
    val offerUpgradeDependencies: Boolean get() = mayEditDraft && hasDraft && dependencies.isNotEmpty()

    /** Whether to offer editing the declared dependencies: the viewer may, and there is a draft to declare them in. */
    val offerEditDependencies: Boolean get() = mayEditDraft && hasDraft

    /**
     * Whether to offer merging a published version this draft is behind into it (ADR 0032, alpha):
     * the viewer may edit the draft, and there is a version it lacks. Merging changes the draft's
     * content, which `MergeReleaseIntoDraft` gates on `TEMPLATE_EDIT`.
     */
    val offerMerge: Boolean get() = mayEditDraft && hasDraft && drafts.behind.isNotEmpty()

    /** The draft is behind a published version, but the viewer may not merge it in: the page says why. */
    val mergeWithheld: Boolean get() = !mayEditDraft && hasDraft && drafts.behind.isNotEmpty()

    companion object {
        /** [changes] by kind, kinds in the order they first appear (resources before catalog settings). */
        fun groupByKind(changes: List<PublishedChange>, translator: Translator = EnglishTexts.translator): List<ChangeGroup> = changes.groupBy { it.kind }.map { (kind, inKind) -> ChangeGroup(pluralOf(kind, inKind.first().typeKey, translator), inKind) }

        /** "16 changes: 13 added, 3 changed"; "1 change: 1 removed"; null when there is none. */
        fun summarize(changes: List<PublishedChange>, translator: Translator = EnglishTexts.translator): String? {
            if (changes.isEmpty()) return null
            val added = changes.count { it.state == CatalogResourceState.NEW }
            val changed = changes.count { it.state == CatalogResourceState.MODIFIED }
            val removed = changes.count { it.state == CatalogResourceState.REMOVED }
            val sorts = listOfNotNull(
                added.takeIf { it > 0 }?.let { translator.t("ep.app.catalog-pages.summary-added", it) },
                changed.takeIf { it > 0 }?.let { translator.t("ep.app.catalog-pages.summary-changed", it) },
                removed.takeIf { it > 0 }?.let { translator.t("ep.app.catalog-pages.summary-removed", it) },
            )
            val total = translator.t("ep.app.catalog-pages.summary-total", changes.size)
            return if (sorts.isEmpty()) total else translator.t("ep.app.catalog-pages.summary-with", total, sorts.joinToString(", "))
        }

        private fun pluralOf(kind: String, typeKey: String, translator: Translator): String = when (typeKey) {
            "template" -> translator.t("ep.app.catalog-pages.plural-template")
            "theme" -> translator.t("ep.app.catalog-pages.plural-theme")
            "stencil" -> translator.t("ep.app.catalog-pages.plural-stencil")
            "codeList" -> translator.t("ep.app.catalog-pages.plural-code-list")
            "attribute" -> translator.t("ep.app.catalog-pages.plural-attribute")
            "font" -> translator.t("ep.app.catalog-pages.plural-font")
            "image" -> translator.t("ep.app.catalog-pages.plural-image")
            "catalog" -> translator.t("ep.app.catalog-pages.plural-catalog")
            "catalogDependency" -> translator.t("ep.app.catalog-pages.plural-dependency")
            else -> if (kind.endsWith("y")) kind.dropLast(1) + "ies" else kind + "s"
        }

        /** `type 'key': reason`, as `ChangeReason` words it. */
        private val REASON = Regex("""^(\S+) '([^']+)': (.+)$""")

        /** A resource type as people say it. */
        fun typeLabel(type: String, text: Translator = EnglishTexts.translator): String = text.let { text ->
            when (type) {
                "template" -> text.t("ep.app.catalog-pages.type-template")
                "theme" -> text.t("ep.app.catalog-pages.type-theme")
                "stencil" -> text.t("ep.app.catalog-pages.type-stencil")
                "codeList" -> text.t("ep.app.catalog-pages.type-code-list")
                "attribute" -> text.t("ep.app.catalog-pages.type-attribute")
                "font" -> text.t("ep.app.catalog-pages.type-font")
                "image" -> text.t("ep.app.catalog-pages.type-image")
                "catalog" -> text.t("ep.app.catalog-pages.type-catalog")
                "catalogDependency" -> text.t("ep.app.catalog-pages.type-dependency")
                else -> type.replaceFirstChar { it.uppercase() }
            }
        }

        /**
         * What a dependency is locked to, said for its change: `locked to v1.0.0` when added,
         * `now locked to v1.1.0 (was v1.0.0)` when moved, `was locked to v1.0.0` when removed. The
         * other catalog settings need no more than their name.
         */
        fun detailOf(change: CatalogSettingChange, translator: Translator = EnglishTexts.translator): String? {
            if (!change.isDependency) return change.description
            fun DependencyLock.words() = when {
                releaseVersion != null -> translator.t("ep.app.catalog-pages.lock-version", releaseVersion)
                draftName != null -> translator.t("ep.app.catalog-pages.lock-draft", draftName)
                else -> translator.t("ep.app.catalog-pages.lock-chosen")
            }
            return when (change.state) {
                CatalogResourceState.NEW -> change.lock?.words()
                CatalogResourceState.MODIFIED -> change.lock?.words()?.let { now -> translator.t("ep.app.catalog-pages.lock-now", now) + change.baseLock?.releaseVersion?.let { " " + translator.t("ep.app.catalog-pages.lock-was", it) }.orEmpty() }
                CatalogResourceState.REMOVED -> change.baseLock?.releaseVersion?.let { translator.t("ep.app.catalog-pages.lock-was-locked", it) }
                CatalogResourceState.RELEASED -> null
            }
        }

        /** Reads the readiness of the draft [drafts] works in, for the current principal. */
        fun of(drafts: CatalogDraftBar, translator: Translator = EnglishTexts.translator): CatalogReleaseReadiness {
            val tenantKey = drafts.tenantKey
            val catalogKey = drafts.catalogKey
            val catalog = drafts.catalog
            val auth = AuthContext.from(SecurityContext.current(), tenantKey)
            val draft = drafts.chosen
            return CatalogReleaseReadiness(
                catalogKey = catalogKey,
                draft = draft,
                drafts = drafts,
                // Without a draft there is nothing that changed, and nothing to declare dependencies in.
                changes = if (draft == null) {
                    CatalogResourceChanges(catalogKey, drafts.releases.firstOrNull()?.version, resources = emptyList())
                } else {
                    GetCatalogResourceChanges(catalog, catalogVersion = drafts.ref).query()
                },
                dependencies = if (draft == null) emptyList() else ListCatalogDependencies(catalog, catalogVersion = drafts.ref).query(),
                mayRelease = auth.has(Permission.CATALOG_RELEASE),
                mayEditDraft = auth.has(Permission.TEMPLATE_EDIT),
                mayMarkReady = auth.has(Permission.TEMPLATE_EDIT),
                // The number this draft needs against its own base: a fix to an older line is numbered on that line.
                numbering = draft?.draftRef?.let { AssessDraftNumber(catalog, it).query() },
                borrowing = if (draft == null) CatalogBorrowing(emptyList(), emptyList()) else GetCatalogBorrowing(catalog, catalogVersion = drafts.ref).query(),
                namespaceHolding = GetCatalogNamespaceHolding(catalog).query(),
                translator = translator,
            )
        }
    }
}
