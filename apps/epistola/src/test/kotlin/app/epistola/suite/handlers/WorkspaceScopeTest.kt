// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.catalog.queries.CatalogReadOnlyReason
import app.epistola.suite.catalog.releases.CatalogRelease
import app.epistola.suite.catalog.releases.CatalogReleaseStatus
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.htmx.CatalogSegment
import app.epistola.suite.security.Permission
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Being inside a catalog (docs/workspace-shell.md): what the context bar calls the version a page
 * works in, what the version menu offers, and the catalog's side nav.
 */
class WorkspaceScopeTest {

    private val letters = CatalogKey.of("letters")

    private val redesignId = "k7m2x9qa"

    private fun next(base: String?) = CatalogRelease(null, CatalogReleaseStatus.DRAFT, base = base, versionId = "n3xtv3rs", isNext = true)

    private fun parallel(name: String, base: String?) = CatalogRelease(null, CatalogReleaseStatus.DRAFT, base = base, versionId = redesignId, name = name)

    private fun release(version: String, liveIn: List<String> = emptyList()) = CatalogRelease(
        version,
        CatalogReleaseStatus.RELEASED,
        versionId = "r" + version.replace(".", ""),
        releasedAt = OffsetDateTime.parse("2026-10-01T10:00:00Z"),
        deployedTo = liveIn,
    )

    private fun bar(
        drafts: List<CatalogRelease>,
        releases: List<CatalogRelease>,
        segment: CatalogSegment = CatalogSegment(letters, namespace = "acme"),
        readOnlyReason: CatalogReadOnlyReason? = null,
        installed: CatalogRelease? = null,
    ) = CatalogDraftBar(
        tenantKey = TenantKey.of("acme"),
        catalogKey = letters,
        catalogName = "Letters",
        editable = readOnlyReason == null,
        segment = segment,
        drafts = drafts,
        releases = releases,
        chosen = segment.draft?.let { id -> drafts.first { it.versionId == id } } ?: drafts.firstOrNull { it.isNext },
        mayOpenDrafts = true,
        mayDiscardDrafts = true,
        installed = installed,
        readOnlyReason = readOnlyReason,
        pageAt = { "/tenants/acme/catalogs/${it.value}/templates" },
    )

    private val everything: (Permission) -> Boolean = { true }

    private val work = listOf(next("1.2.0"), parallel("Redesign", "1.1.0"))
    private val onRedesign = CatalogSegment(letters, redesignId, "acme")
    private val published = listOf(release("1.2.0", liveIn = listOf("production")), release("1.1.0", liveIn = listOf("test")))

    @Test
    fun `the bar names the next version plainly, parallel work by its name`() {
        assertThat(WorkspaceBuilder.scope(bar(work, published), null, "/tenants/acme/templates", everything).versionLabel.english())
            .isEqualTo("Next release")

        val parallel = WorkspaceBuilder.scope(bar(work, published, onRedesign), null, "/tenants/acme/templates", everything)
        assertThat(parallel.versionLabel.english()).isEqualTo("Redesign")
        assertThat(parallel.sideWork).isTrue()
    }

    @Test
    fun `a published version's page and a catalog that cannot be changed here each say so`() {
        assertThat(WorkspaceBuilder.scope(bar(work, published), "v1.1.0, published", "/tenants/acme/catalogs/acme/letters/releases/1.1.0", everything).versionLabel.english())
            .isEqualTo("v1.1.0, published")

        val supplied = WorkspaceBuilder.scope(bar(emptyList(), published, readOnlyReason = CatalogReadOnlyReason.SUPPLIED_BY_EPISTOLA, installed = release("1.2.0")), null, "/", everything)
        assertThat(supplied.versionLabel.english()).isEqualTo("v1.2.0")
        assertThat(supplied.readOnly).isTrue()
        assertThat(supplied.bar.readOnlyReason).isEqualTo(CatalogReadOnlyReason.SUPPLIED_BY_EPISTOLA)
        assertThat(supplied.offerVersionMenu).isFalse()
        assertThat(supplied.statusHref).`as`("nothing to publish in a catalog that cannot be changed here").isNull()

        val runOnly = WorkspaceBuilder.scope(bar(emptyList(), emptyList(), readOnlyReason = CatalogReadOnlyReason.EDITING_DISABLED), null, "/", everything)
        assertThat(runOnly.versionLabel.english()).isEqualTo("No release yet")
        assertThat(runOnly.bar.readOnlyReason).isEqualTo(CatalogReadOnlyReason.EDITING_DISABLED)
    }

    @Test
    fun `the version menu lists the next version first, then parallel work by name and what it started from, each at the same page`() {
        val versions = WorkspaceBuilder.scope(bar(work, published), null, "/tenants/acme/templates", everything).versions

        assertThat(versions.map { it.label.english() to it.detail?.english() }).containsExactly(
            "Next release" to "Based on v1.2.0",
            "Redesign" to "Parallel work, started from v1.1.0",
        )
        // The same from every page, so the bar is not sent again while moving around in a version; the
        // switch takes the page along (VersionSwitch).
        assertThat(versions.map { it.href }).containsExactly(
            "/tenants/acme/catalogs/acme/letters/switch",
            "/tenants/acme/catalogs/acme/letters@$redesignId/switch",
        )
        assertThat(versions.first().current).isTrue()
    }

    @Test
    fun `the catalog nav carries the page's segment to content, the plain key to versions and where it is live`() {
        val nav = CatalogNav.sections(bar(work, published, onRedesign), "/tenants/acme/catalogs/acme/letters@$redesignId/stencils/footer", everything).flatten()

        assertThat(nav.associate { it.key to it.href }).containsEntry("templates", "/tenants/acme/catalogs/acme/letters@$redesignId/templates")
            .containsEntry("stencils", "/tenants/acme/catalogs/acme/letters@$redesignId/stencils")
            .containsEntry("dependencies", "/tenants/acme/catalogs/acme/letters@$redesignId/dependencies")
            .containsEntry("settings", "/tenants/acme/catalogs/acme/letters@$redesignId/settings")
            .containsEntry("versions", "/tenants/acme/catalogs/acme/letters/releases")
            .containsEntry("deployments", "/tenants/acme/catalogs/acme/letters/deployments")
            .`as`("parallel work's overview is its draft page").containsEntry("overview", "/tenants/acme/catalogs/acme/letters@$redesignId/draft")
        assertThat(nav.filter { it.active }.map { it.key }).containsExactly("stencils")
    }

    @Test
    fun `parts the viewer may not see are left out of the catalog nav`() {
        val nav = CatalogNav.sections(bar(work, published), "/", { it != Permission.REFERENCE_VIEW }).flatten().map { it.key }

        assertThat(nav).contains("stencils", "themes", "images").doesNotContain("fonts", "attributes", "code-lists", "data-types")
    }

    @Test
    fun `each page of a catalog lights up its own item`() {
        assertThat(CatalogNav.activeKey("/tenants/acme/catalogs/acme/letters/browse", "acme/letters")).isEqualTo("overview")
        assertThat(CatalogNav.activeKey("/tenants/acme/catalogs/acme/letters@$redesignId/draft", "acme/letters")).isEqualTo("overview")
        assertThat(CatalogNav.activeKey("/tenants/acme/catalogs/acme/letters/releases/1.2.0", "acme/letters")).isEqualTo("versions")
        assertThat(CatalogNav.activeKey("/tenants/acme/catalogs/acme/letters/deployments", "acme/letters")).isEqualTo("deployments")
        assertThat(CatalogNav.activeKey("/tenants/acme/catalogs/acme/letters/templates/invoice", "acme/letters")).isEqualTo("templates")
        assertThat(CatalogNav.activeKey("/tenants/acme/catalogs/acme/letters/code-lists/countries", "acme/letters")).isEqualTo("code-lists")
        assertThat(CatalogNav.activeKey("/tenants/acme/catalogs/acme/shared/browse", "acme/letters")).`as`("another catalog").isNull()
    }

    @Test
    fun `the way back names the catalog, and the parallel work when it was that`() {
        assertThat(WorkspaceBuilder.backLabel(WorkspaceBuilder.scope(bar(work, published), null, "/", everything)).english()).isEqualTo("Back to the Letters catalog")
        assertThat(WorkspaceBuilder.backLabel(WorkspaceBuilder.scope(bar(work, published, onRedesign), null, "/", everything)).english())
            .`as`("a name as people wrote it").isEqualTo("Back to the Letters catalog, Redesign")
        val demo = WorkspaceBuilder.scope(bar(work, published).copy(catalogName = "Epistola Demo Catalog"), null, "/", everything)
        assertThat(WorkspaceBuilder.backLabel(demo).english()).`as`("no second \"catalog\"").isEqualTo("Back to Epistola Demo Catalog")
    }

    @Test
    fun `templates lead the group of what the catalog holds, and quality sits with the overview when it is on`() {
        val sections = CatalogNav.sections(bar(work, published), "/tenants/acme/catalogs/acme/letters/quality", everything, qualityAvailable = true)

        assertThat(sections[0].map { it.key }).containsExactly("overview", "quality")
        assertThat(sections[1].map { it.key }).containsExactly("templates", "stencils", "themes", "images", "fonts", "attributes", "code-lists", "data-types")
        assertThat(sections[0].first { it.key == "quality" }.href).isEqualTo("/tenants/acme/catalogs/acme/letters/quality")
        assertThat(sections.flatten().filter { it.active }.map { it.key }).containsExactly("quality")
        assertThat(CatalogNav.sections(bar(work, published), "/", everything).flatten().map { it.key }).doesNotContain("quality")
    }

    @Test
    fun `a page missing from a version leads to its section in that version, and to the version's overview`() {
        val template = CatalogNav.sectionOf("/tenants/acme/catalogs/acme/letters@$redesignId/templates/invoice/variants/standard/editor")!!
        assertThat(template.label).isEqualTo("Templates")
        assertThat(template.href).isEqualTo("/tenants/acme/catalogs/acme/letters@$redesignId/templates")
        assertThat(template.overviewHref).isEqualTo("/tenants/acme/catalogs/acme/letters@$redesignId/draft")

        val stencil = CatalogNav.sectionOf("/tenants/acme/catalogs/acme/letters/stencils/header")!!
        assertThat(stencil.href).isEqualTo("/tenants/acme/catalogs/acme/letters/stencils")
        assertThat(stencil.overviewHref).isEqualTo("/tenants/acme/catalogs/acme/letters/browse")

        assertThat(CatalogNav.sectionOf("/tenants/acme/environments/test")).`as`("not a catalog page").isNull()
        assertThat(CatalogNav.sectionOf("/tenants/acme/templates/letters")).`as`("a section list itself").isNull()
    }
}
