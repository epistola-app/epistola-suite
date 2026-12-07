// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.releases

import app.epistola.catalog.protocol.CatalogDependency
import app.epistola.catalog.protocol.CatalogInfo
import app.epistola.suite.catalog.CatalogContent
import app.epistola.suite.catalog.CatalogContentBuilder
import app.epistola.suite.catalog.SemVer
import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.dependencies.UseCompatibility
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.revisions.ReleaseContentAssembler
import app.epistola.suite.catalog.types.ChangeContext
import app.epistola.suite.catalog.types.ResourceTypes
import app.epistola.suite.catalog.types.SchemaResolution
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantKey
import org.springframework.stereotype.Component

/**
 * What kind of change a draft holds against its base, lowest first (contract ADR 0001 "A hotfix may
 * not break anything", ADR 0002 renumber warnings). [BREAKING] needs a major version, [ADDITIVE] at
 * least a minor, [NONE] fits a patch.
 */
enum class ChangeKind { NONE, ADDITIVE, BREAKING }

/** One reason a draft's changes are [kind], naming the resource ([type], [key]) it is about. */
data class ChangeReason(val kind: ChangeKind, val type: String, val key: String, val reason: String) {
    override fun toString(): String = "$type '$key': $reason"
}

/** What a draft changed against its base that is more than a fix, every reason with its kind. */
data class ChangeAssessment(val reasons: List<ChangeReason>) {
    /** The highest kind of the reasons; [ChangeKind.NONE] when there are none. */
    val kind: ChangeKind get() = reasons.maxOfOrNull { it.kind } ?: ChangeKind.NONE

    /** The reasons above [allowed], breaking ones first. */
    fun above(allowed: ChangeKind): List<ChangeReason> = reasons.filter { it.kind > allowed }.sortedByDescending { it.kind }
}

/** Which part of a version number a new version raises over its base. */
enum class VersionStep(
    /** The highest kind of change this step may carry. */
    val allows: ChangeKind,
) {
    PATCH(ChangeKind.NONE),
    MINOR(ChangeKind.ADDITIVE),
    MAJOR(ChangeKind.BREAKING),
    ;

    companion object {
        /** The step from [base] to [to]; null when [to] is not above [base]. */
        fun between(base: SemVer, to: SemVer): VersionStep? = when {
            to <= base -> null
            to.major != base.major -> MAJOR
            to.minor != base.minor -> MINOR
            else -> PATCH
        }
    }
}

/**
 * Compares a draft's content with its base release's and says, resource by resource, which changes
 * are breaking and which additive (contract ADR 0001 lists what a hotfix may not change; ADR 0002
 * measures a renumber's version against it). Anything not listed here is a fix: [ChangeKind.NONE].
 *
 * - **Resources**: one removed is breaking, one added additive. Applies to every type.
 * - **Template data contract**: it must accept every input the base accepted. Narrowed is breaking
 *   ([SchemaCompatibilityChecker], which answers exactly that); any other change widens it, additive.
 *   A contract where there was none narrows (breaking); dropping it accepts anything (additive).
 * - **Variants**: one removed is breaking, one added additive. Changed attributes are breaking: a
 *   request that selected the variant by them may get another.
 * - **Stencil interface**: by the rule that decides whether an instance still fits
 *   ([StencilInstances.placeholders], [StencilInstances.mustBind]): a placeholder removed, or a
 *   parameter an instance must now bind, is breaking; so is a parameter whose type changed, which a
 *   binding of the old type no longer satisfies. A placeholder or optional parameter added, a parameter
 *   no longer required, or one removed (an instance's binding of it is ignored), is additive.
 * - **Attribute definitions**: allowed values removed, a restriction where there was none, or another
 *   code-list binding is breaking; values added, or the restriction lifted, is additive.
 * - **Code-list entries**: a code removed is breaking; a code added, or an entry's label, order or
 *   hidden flag changed, additive (ADR 0001 keeps entries unchanged in a hotfix; a hidden entry stays
 *   valid for what used it).
 * - **Declared dependencies**: what a catalog depends on is not part of what others rely on, so a
 *   dependency added is additive (an installation now brings it along), and one removed or its range
 *   changed is no change at all. A lock moved to another version of a dependency is breaking only when
 *   that version breaks a resource this catalog uses ([lockMove], the per-use check of
 *   `UseCompatibility`); otherwise it is a fix, whatever the step in its number. Without [lockMove] a
 *   lock move is a fix.
 * - **Presets** (contract ADR 0007): a catalog's available presets include those of the catalogs it
 *   uses, so content elsewhere may name one. One removed is breaking, one added additive, one renamed
 *   or described differently a fix.
 * - **Default theme and license**: a fix. The default theme decides how this catalog's templates
 *   that name no theme look, as a theme's own content does, which is a fix too; nothing another
 *   catalog or a caller relies on changes. The license is about the content, not part of it.
 */
class ChangeKindEvaluator(
    /** Each type says what a change of one of its resources means (ADR 0039). */
    private val types: ResourceTypes,
    /** What moving dependency `catalogKey`'s lock from one version to another breaks of what is used, as reasons. */
    private val lockMove: ((catalogKey: String, from: String, to: String) -> List<String>)? = null,
) {

    /** [context] reads a schema as [base] and [draft] resolve it; as stored when their versions are not at hand. */
    fun evaluate(base: CatalogContent, draft: CatalogContent, context: ChangeContext = ChangeContext.AS_STORED): ChangeAssessment {
        val reasons = mutableListOf<ChangeReason>()
        val before = base.resourceDetails.mapValues { it.value.resource }
        val after = draft.resourceDetails.mapValues { it.value.resource }
        for (key in (before.keys + after.keys).sorted()) {
            val type = key.substringBefore('/')
            val resourceKey = key.substringAfter('/')
            fun reason(kind: ChangeKind, text: String) {
                reasons += ChangeReason(kind, type, resourceKey, text)
            }
            val old = before[key]
            val new = after[key]
            when {
                new == null -> reason(ChangeKind.BREAKING, "removed")
                old == null -> reason(ChangeKind.ADDITIVE, "added")
                else -> types.changes(old, new, context).forEach { reason(it.kind, it.text) }
            }
        }
        reasons += dependencies(base.catalogDependencies.orEmpty(), draft.catalogDependencies.orEmpty())
        reasons += settings(base.catalog, draft.catalog)
        return ChangeAssessment(reasons)
    }

    /** The presets, the default theme and the license (contract ADR 0007): what the catalog holds beside its resources. */
    private fun settings(old: CatalogInfo, new: CatalogInfo): List<ChangeReason> {
        val reasons = mutableListOf<ChangeReason>()
        val was = old.presets.associateBy { it.key }
        val now = new.presets.associateBy { it.key }
        (was.keys - now.keys).sorted().forEach { reasons += ChangeReason(ChangeKind.BREAKING, "preset", it, "removed, while content of a catalog that uses this one may name it") }
        (now.keys - was.keys).sorted().forEach { reasons += ChangeReason(ChangeKind.ADDITIVE, "preset", it, "added") }
        was.keys.intersect(now.keys).sorted().filter { was[it] != now[it] }.forEach { reasons += ChangeReason(ChangeKind.NONE, "preset", it, "renamed or described differently") }
        // The own catalog's theme is the same whether or not the reference names its alias.
        fun CatalogInfo.theme() = defaultTheme?.let { (it.catalogKey ?: key) to it.key }
        // Another default theme or license is a minor change: what a template renders with, or the terms
        // it is used under, change for everyone who uses the catalog, though nothing they do stops working.
        if (old.theme() != new.theme()) reasons += ChangeReason(ChangeKind.ADDITIVE, "catalog", "defaultTheme", "templates without a theme of their own render with another one")
        if (old.license != new.license) reasons += ChangeReason(ChangeKind.ADDITIVE, "catalog", "license", "changed")
        return reasons
    }

    private fun dependencies(old: List<CatalogDependency>, new: List<CatalogDependency>): List<ChangeReason> {
        fun CatalogDependency.id() = "$registry/$namespace/$catalogKey"
        val was = old.associateBy { it.id() }
        val now = new.associateBy { it.id() }
        fun reason(kind: ChangeKind, id: String, text: String) = ChangeReason(kind, "dependency", id, text)
        val reasons = mutableListOf<ChangeReason>()
        (was.keys - now.keys).sorted().forEach { reasons += reason(ChangeKind.NONE, it, "no longer used") }
        (now.keys - was.keys).sorted().forEach { reasons += reason(ChangeKind.ADDITIVE, it, "added; an installation brings it along") }
        for (id in was.keys.intersect(now.keys).sorted()) {
            val before = was.getValue(id)
            val after = now.getValue(id)
            // A declaration not locked yet is locked when the draft is released: nothing to compare.
            val lockedBefore = before.releaseVersion?.takeIf { SemVer.parseOrNull(it) != null } ?: continue
            val lockedAfter = after.releaseVersion?.takeIf { SemVer.parseOrNull(it) != null } ?: continue
            if (lockedBefore == lockedAfter) continue
            val broken = lockMove?.invoke(after.catalogKey, lockedBefore, lockedAfter).orEmpty()
            reasons += if (broken.isEmpty()) {
                reason(ChangeKind.NONE, id, "now uses v$lockedAfter instead of v$lockedBefore, which fits what is used")
            } else {
                reason(ChangeKind.BREAKING, id, "v$lockedAfter breaks what is used of it: " + broken.joinToString("; "))
            }
        }
        return reasons
    }
}

/**
 * What the draft the running message targets changed against release [base], by [ChangeKindEvaluator].
 * The caller targets the draft (a [CatalogReleaseScoped] message); the base is read from the content
 * its release retained.
 */
@Component
class DraftChangeKinds(
    private val jdbi: org.jdbi.v3.core.Jdbi,
    private val contentBuilder: CatalogContentBuilder,
    private val releases: ReleaseContentAssembler,
    private val compatibility: UseCompatibility,
    private val types: ResourceTypes,
    private val schemas: SchemaResolution,
) {

    /**
     * Null when the catalog has no release [base], so there is nothing to compare. The catalogs the
     * draft uses are declared as it starts using them ([app.epistola.suite.catalog.dependencies.UsedCatalogDeclarer]),
     * so its declarations are what it is released with.
     */
    fun against(at: ContentVersion, base: String): ChangeAssessment? {
        val catalog = at.catalog
        val released = releases.assemble(catalog, base)?.content ?: return null
        val draft = contentBuilder.build(at)
        // A dependency's newer version counts only for what the draft uses of it.
        val evaluator = ChangeKindEvaluator(types) { dependency, from, to ->
            // The catalog the alias names, by the draft's declaration of it (ADR 0034, section 9).
            val target = app.epistola.suite.catalog.CatalogReferences.resolve(catalog, dependency, draft.catalogDependencies.orEmpty().map(app.epistola.suite.catalog.dependencies.CatalogDependencyDeclaration::of))
            if (target == null) {
                emptyList()
            } else {
                compatibility.breaks(target, from, to, UseCompatibility.usedOf(draft.dependencies.orEmpty(), dependency))
                    .map { "${typeName(it.type)} '${it.key}': ${it.reason}" }
            }
        }
        // Schemas as the release and the draft each resolve them (ADR 0061 section 7).
        val baseVersion = jdbi.withHandle<java.util.UUID?, Exception> { ContentVersions.release(it, catalog, base) }
        val context = ChangeContext(baseVersion?.let { schemas.fieldsIn(ContentVersion(catalog, it)) } ?: { it }, schemas.fieldsIn(at))
        val assessment = evaluator.evaluate(released, draft, context)
        // Newer rendering defaults change what every document looks like: a minor (#1127).
        val renderedWith = jdbi.withHandle<Int?, Exception> { handle ->
            handle.createQuery("SELECT rendering_defaults_version FROM catalog_versions WHERE state = 'released' AND tenant_key = :t AND catalog_id = ${catalogAt("t", "c")} AND version = :v")
                .bind("t", catalog.tenantKey)
                .bindCatalog("c", catalog)
                .bind("v", base)
                .map { rs, _ -> rs.getObject(1) as Int? }
                .list()
                .firstOrNull()
        }
        val current = app.epistola.generation.pdf.RenderingDefaults.CURRENT.version
        if (renderedWith == null || renderedWith == current) return assessment
        return ChangeAssessment(assessment.reasons + ChangeReason(ChangeKind.ADDITIVE, "catalog", "renderingDefaults", "rendered with V$current instead of V$renderedWith, so documents may look different"))
    }
}

private fun typeName(type: String): String = if (type == "codeList") "code list" else type
