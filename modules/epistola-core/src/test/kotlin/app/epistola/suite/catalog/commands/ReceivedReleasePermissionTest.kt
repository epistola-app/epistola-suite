// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.commands

import app.epistola.catalog.archive.CatalogArchiveReader
import app.epistola.suite.catalog.queries.ListCatalogReleaseSummaries
import app.epistola.suite.catalog.releases.ReleaseChannel
import app.epistola.suite.catalog.releases.ReleaseProvenance
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.EpistolaPrincipal
import app.epistola.suite.security.PermissionDeniedException
import app.epistola.suite.security.TenantRole
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.themes.commands.CreateTheme
import app.epistola.suite.themes.commands.UpdateTheme
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import app.epistola.catalog.canonical.CatalogCanonicalizer as PortableCatalogCanonicalizer

/**
 * Receiving a release into a catalog the tenant already has puts new content where its consumers
 * look, which is releasing: the publisher's `CATALOG_RELEASE`, not only the administrator's
 * `CATALOG_MANAGE`. Deleting a release is releasing too, as it frees the number for other content
 * (EPIS-2026-011).
 */
class ReceivedReleasePermissionTest : IntegrationTestBase() {

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    private fun member(tenantKey: TenantKey, vararg roles: TenantRole) = EpistolaPrincipal(
        userId = UserKey.of(UUID.randomUUID().toString()),
        externalId = "release-perm-${UUID.randomUUID()}",
        email = "member@example.com",
        displayName = "Member",
        tenantMemberships = mapOf(tenantKey to roles.toSet()),
        currentTenantId = tenantKey,
    )

    /** A catalog released at 1.0.0 whose next version has changes of its own, and an edited copy of 1.0.0 relabelled 99.0.0. */
    private fun releasedCatalogAndForgery(tenantKey: TenantKey, key: CatalogKey): Pair<CatalogId, ByteArray> {
        val catalog = testCatalog(tenantKey, key)
        val theme = ThemeId(ThemeKey.of("brand"), catalog)
        val forged = withMediator {
            CreateCatalog(tenantKey = tenantKey, id = key, name = key.value).execute()
            CreateTheme(id = theme, name = "Approved", catalogVersion = null).execute()
            MarkCatalogReady(catalog, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()
            val zip = ExportCatalogZip(catalog = catalog, version = "1.0.0").execute().zipBytes
            UpdateTheme(theme, name = "Work in progress", catalogVersion = null).execute()
            relabel(zip, "99.0.0")
        }
        return catalog to forged
    }

    @Test
    fun `an administrator without CATALOG_RELEASE cannot record a release into an existing catalog`() {
        val tenant = createTenant("Received Release Admin")
        val (catalog, forged) = releasedCatalogAndForgery(tenant.id, CatalogKey.of("approved"))

        assertThatThrownBy {
            runAs(member(tenant.id, TenantRole.TENANT_ADMINISTRATOR, TenantRole.CONTENT_VIEWER)) {
                ImportCatalogZip(tenantKey = tenant.id, zipBytes = forged, provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute()
            }
        }.isInstanceOf(PermissionDeniedException::class.java)

        assertThat(withMediator { ListCatalogReleaseSummaries(catalog).query().map { it.version } }).containsExactly("1.0.0")
    }

    @Test
    fun `a publisher records a release into an existing catalog`() {
        val tenant = createTenant("Received Release Publisher")
        val (catalog, forged) = releasedCatalogAndForgery(tenant.id, CatalogKey.of("approved"))

        runAs(member(tenant.id, TenantRole.TENANT_ADMINISTRATOR, TenantRole.CONTENT_VIEWER, TenantRole.CONTENT_PUBLISHER)) {
            ImportCatalogZip(tenantKey = tenant.id, zipBytes = forged, provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute()
        }

        assertThat(withMediator { ListCatalogReleaseSummaries(catalog).query().map { it.version } }).containsExactly("99.0.0", "1.0.0")
    }

    @Test
    fun `an administrator without CATALOG_RELEASE cannot delete a release`() {
        val tenant = createTenant("Received Release Delete")
        val (catalog, _) = releasedCatalogAndForgery(tenant.id, CatalogKey.of("approved"))

        assertThatThrownBy {
            runAs(member(tenant.id, TenantRole.TENANT_ADMINISTRATOR, TenantRole.CONTENT_VIEWER)) {
                DeleteCatalogRelease(catalog = catalog, version = "1.0.0").execute()
            }
        }.isInstanceOf(PermissionDeniedException::class.java)
    }

    /** The archive with every "Approved" renamed, a new release id, and [version]; fingerprint recomputed. */
    private fun relabel(zip: ByteArray, version: String): ByteArray {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { z ->
            generateSequence { z.nextEntry }.filterNot { it.isDirectory }.forEach { entries[it.name] = z.readAllBytes() }
        }
        entries.replaceAll { _, bytes -> String(bytes).replace("\"Approved\"", "\"Edited\"").toByteArray() }
        val manifest = objectMapper.readTree(entries["catalog.json"]!!) as ObjectNode
        val release = manifest.get("release") as ObjectNode
        release.put("version", version)
        release.put("releaseId", UUID.randomUUID().toString().replace("-", "").take(8))
        release.remove("fingerprint")
        entries["catalog.json"] = objectMapper.writeValueAsBytes(manifest)
        val archive = CatalogArchiveReader.read(ByteArrayInputStream(zip(entries))).archive!!
        release.put("fingerprint", archive.use { PortableCatalogCanonicalizer.currentQualifiedFingerprint(it).toString() })
        entries["catalog.json"] = objectMapper.writeValueAsBytes(manifest)
        return zip(entries)
    }

    private fun zip(entries: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
    }.toByteArray()
}
