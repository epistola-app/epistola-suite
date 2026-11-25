// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.revisions

import app.epistola.suite.assets.AssetMediaType
import app.epistola.suite.assets.commands.DeleteAsset
import app.epistola.suite.assets.commands.UploadAsset
import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeleteCatalog
import app.epistola.suite.catalog.commands.DeleteCatalogRelease
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.common.ids.VersionId
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.MarkVariantReady
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.model.Node
import app.epistola.suite.templates.model.TemplateDocument
import app.epistola.suite.templates.model.ThemeRef
import app.epistola.suite.templates.queries.variants.GetVariantContent
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestImages
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withRequiredDataExample
import app.epistola.suite.themes.commands.CreateTheme
import app.epistola.suite.themes.commands.DeleteTheme
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration

/**
 * Reclaiming what releases hold.
 *
 * Two moments make content unreachable: deleting a release, and deleting a catalog, whose releases
 * cascade away with it. Both remove rows only; the content collector then takes what nothing names,
 * past its grace period (ADR 0033), with the binaries and references it carried. These tests delete,
 * then run the collector as its nightly run would, the contents aged past the grace period.
 *
 * The case that makes it more than a `DELETE` is a template: each variant's model is a content its
 * own row names, so a release that is kept keeps its templates' models.
 */
class RevisionCollectionTest : IntegrationTestBase() {

    @Autowired
    private lateinit var jdbi: Jdbi

    @Test
    fun `deleting a release collects its content`() {
        val tenant = createTenant("Forget Content")
        val key = CatalogKey.of("forget-cat")
        withMediator {
            CreateCatalog(tenantKey = tenant.id, id = key, name = "Forget cat").execute()
            CreateTheme(id = ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(tenant.id), key)), name = "Brand", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(tenant.id, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(tenant.id, key), version = "1.0.0", notes = "first", catalogVersion = null).execute()
            // The next version holds the same content as a draft row (ADR 0033); without it, only the
            // release reaches it.
            DeleteTheme(ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(tenant.id), key)), catalogVersion = null).execute()

            assertThat(revisionCount(tenant.id)).`as`("released content is retained").isGreaterThan(0)

            assertThat(DeleteCatalogRelease(testCatalog(tenant.id, key), "1.0.0").execute()).isTrue()
            assertThat(entryCount(tenant.id)).`as`("its rows go at once").isZero()

            collectPastGrace(tenant.id)

            assertThat(revisionCount(tenant.id)).`as`("and its content once the collector finds nothing reaches it").isZero()
        }
        assertThat(releaseRow(tenant.id.value, "forget-cat", "1.0.0")).`as`("the release is gone with it").isNull()
    }

    /**
     * A template's models are its variants' contents, which their own rows name (ADR 0033).
     * Collecting by "nothing in release_resources names it" would delete every model and leave each
     * template unassemblable — and a round-trip test of the *other* release would still pass, because
     * it has its own.
     */
    @Test
    fun `a release that is kept keeps the models its templates reference`() {
        val tenant = createTenant("Forget Shared")
        val key = CatalogKey.of("shared-cat")
        val catalog = testCatalog(TenantId(tenant.id), key)
        withMediator {
            CreateCatalog(tenantKey = tenant.id, id = key, name = "Shared cat").execute()
            // Published, not merely created: a release takes published versions only, so a draft
            // template carries no model and would write no model revision to reason about.
            publishTemplate(TemplateId(TemplateKey.of("invoice"), catalog))
            MarkCatalogReady(testCatalog(tenant.id, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(tenant.id, key), version = "1.0.0", catalogVersion = null).execute()

            publishTemplate(TemplateId(TemplateKey.of("letter"), catalog))
            MarkCatalogReady(testCatalog(tenant.id, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(tenant.id, key), version = "1.1.0", catalogVersion = null).execute()

            val models = modelsOf(tenant.id, "1.1.0")
            assertThat(models).`as`("a template's model is a revision of its own").isNotEmpty()

            DeleteCatalogRelease(testCatalog(tenant.id, key), "1.0.0").execute()

            assertThat(storedOf(tenant.id, models))
                .`as`("1.1.0 still holds the invoice, so its model is still reachable")
                .containsExactlyInAnyOrderElementsOf(models)
        }

        // And 1.1.0 is still readable as released, which is what those models are for.
        withMediator {
            assertThat(ReleaseResourceStoreProbe(jdbi).entryCount(tenant.id, "shared-cat", "1.1.0")).isGreaterThan(0)
        }
    }

    /**
     * Deleting a catalog cascades its releases away, and their rows with them, leaving their contents
     * unreachable; the collector takes them, and with them the `resource_binaries` that held bytes.
     */
    @Test
    fun `deleting a catalog collects the revisions its releases held`() {
        val tenant = createTenant("Delete Catalog")
        val key = CatalogKey.of("doomed-cat")
        withMediator {
            CreateCatalog(tenantKey = tenant.id, id = key, name = "Doomed cat").execute()
            CreateTheme(id = ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(tenant.id), key)), name = "Brand", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(tenant.id, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(tenant.id, key), version = "1.0.0", catalogVersion = null).execute()

            assertThat(revisionCount(tenant.id)).isGreaterThan(0)

            DeleteCatalog(catalog = testCatalog(tenant.id, key)).execute()
            collectPastGrace(tenant.id)

            assertThat(revisionCount(tenant.id))
                .`as`("the catalog's content went with it, instead of outliving it unreachably")
                .isZero()
            assertThat(binaryCount(tenant.id)).isZero()
        }
    }

    /**
     * What the reclaim is actually for. A release holds an image's bytes through
     * `resource_binaries`, which is what stops the content sweep taking them when the asset is
     * deleted from the working copy. Once the release is deleted and the collector has taken its
     * content, nothing holds them, so the collector's blob pass may take them.
     */
    @Test
    fun `deleting a release releases the hold on the bytes it kept`() {
        val tenant = createTenant("Forget Blobs")
        val key = CatalogKey.of("blob-cat")
        withMediator {
            CreateCatalog(tenantKey = tenant.id, id = key, name = "Blob cat").execute()
            val asset = UploadAsset(
                catalog = testCatalog(tenant.id, key),
                name = "held.png",
                mediaType = AssetMediaType.PNG,
                content = TestImages.uniquePng(),
                width = 1,
                height = 1,
                catalogVersion = null,
            ).execute().id
            MarkCatalogReady(testCatalog(tenant.id, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(tenant.id, key), version = "1.0.0", catalogVersion = null).execute()
            DeleteAsset(tenant.id, asset, catalogVersion = null).execute()

            assertThat(binaryCount(tenant.id))
                .`as`("only the release holds those bytes now")
                .isGreaterThan(0)

            DeleteCatalogRelease(testCatalog(tenant.id, key), "1.0.0").execute()
            collectPastGrace(tenant.id)

            assertThat(binaryCount(tenant.id))
                .`as`("nothing holds them any more, so the sweep may take them")
                .isZero()
        }
    }

    /**
     * Deleting a release moves the catalog's current release, and that is the part that matters:
     * `released_at` is what the drift rule compares the working copy against, so a current release
     * naming a deleted one would make every catalog screen report drift against something that no
     * longer exists. Since ADR 0036 it is a view over the released rows, so it cannot.
     */
    @Test
    fun `deleting the latest release points the catalog at the one before it`() {
        val tenant = createTenant("Delete Latest")
        val key = CatalogKey.of("latest-cat")
        val catalog = testCatalog(TenantId(tenant.id), key)
        withMediator {
            CreateCatalog(tenantKey = tenant.id, id = key, name = "Latest cat").execute()
            CreateTheme(id = ThemeId(ThemeKey.of("brand"), catalog), name = "Brand", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(tenant.id, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(tenant.id, key), version = "1.0.0", catalogVersion = null).execute()
            CreateTheme(id = ThemeId(ThemeKey.of("second"), catalog), name = "Second", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(tenant.id, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(tenant.id, key), version = "1.1.0", catalogVersion = null).execute()

            assertThat(pointer(tenant.id.value, "latest-cat")["released_version"]).isEqualTo("1.1.0")

            assertThat(DeleteCatalogRelease(testCatalog(tenant.id, key), "1.1.0").execute()).isTrue()

            val after = pointer(tenant.id.value, "latest-cat")
            assertThat(after["released_version"]).`as`("back to the release before it").isEqualTo("1.0.0")
            assertThat(after["released_fingerprint"]).`as`("and its fingerprint, not the deleted one's")
                .isEqualTo(releaseFingerprint(tenant.id.value, "latest-cat", "1.0.0"))
            assertThat(after["released_at"]).isNotNull()
        }
    }

    @Test
    fun `deleting an older release leaves the pointer where it is`() {
        val tenant = createTenant("Delete Older")
        val key = CatalogKey.of("older-cat")
        val catalog = testCatalog(TenantId(tenant.id), key)
        withMediator {
            CreateCatalog(tenantKey = tenant.id, id = key, name = "Older cat").execute()
            CreateTheme(id = ThemeId(ThemeKey.of("brand"), catalog), name = "Brand", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(tenant.id, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(tenant.id, key), version = "1.0.0", catalogVersion = null).execute()
            CreateTheme(id = ThemeId(ThemeKey.of("second"), catalog), name = "Second", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(tenant.id, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(tenant.id, key), version = "1.1.0", catalogVersion = null).execute()

            DeleteCatalogRelease(testCatalog(tenant.id, key), "1.0.0").execute()

            assertThat(pointer(tenant.id.value, "older-cat")["released_version"])
                .`as`("1.1.0 is still the current release")
                .isEqualTo("1.1.0")
        }
    }

    @Test
    fun `deleting the only release leaves the catalog never released`() {
        val tenant = createTenant("Delete Only")
        val key = CatalogKey.of("only-cat")
        withMediator {
            CreateCatalog(tenantKey = tenant.id, id = key, name = "Only cat").execute()
            CreateTheme(id = ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(tenant.id), key)), name = "Brand", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(tenant.id, key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(tenant.id, key), version = "1.0.0", catalogVersion = null).execute()
            // Only the release reaches the theme's content once the next version holds it no more.
            DeleteTheme(ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(tenant.id), key)), catalogVersion = null).execute()

            DeleteCatalogRelease(testCatalog(tenant.id, key), "1.0.0").execute()

            val after = pointer(tenant.id.value, "only-cat")
            assertThat(after["released_version"]).`as`("cleared, not left naming a deleted release").isNull()
            assertThat(after["released_fingerprint"]).isNull()
            assertThat(after["released_at"]).isNull()
            collectPastGrace(tenant.id)
            assertThat(revisionCount(tenant.id)).`as`("and its content goes with the collector").isZero()
            assertThat(DeleteCatalogRelease(testCatalog(tenant.id, key), "1.0.0").execute())
                .`as`("a second click has nothing to delete")
                .isFalse()
        }
    }

    /**
     * Runs the collector as its nightly run would, this tenant's contents aged past the grace period.
     * Raw SQL: `stored_at` is database time, which no command can set in the past.
     */
    private fun collectPastGrace(tenantKey: TenantKey) {
        jdbi.useHandle<Exception> {
            it.createUpdate("UPDATE resource_contents SET stored_at = NOW() - INTERVAL '3 days' WHERE tenant_key = :t").bind("t", tenantKey).execute()
        }
        ResourceContentCollector(jdbi, StorageGcProperties(grace = Duration.ofDays(1), pause = Duration.ZERO), SimpleMeterRegistry()).collect(tenantKey)
    }

    /** Creates a template, gives it a document and publishes it, so a release can carry a model. */
    private fun publishTemplate(templateId: TemplateId) {
        val variant = VariantId(VariantKey.INITIAL, templateId)
        CreateDocumentTemplate(templateId, templateId.key.value, catalogVersion = null).execute().withRequiredDataExample()
        UpdateVariantContent(
            variant,
            TemplateDocument(
                modelVersion = 1,
                root = "root",
                nodes = mapOf("root" to Node(id = "root", type = "root")),
                slots = emptyMap(),
                themeRef = ThemeRef.Inherit,
            ),
            catalogVersion = null,
        ).execute()
        MarkVariantReady(variant, catalogVersion = null).execute()
    }

    /**
     * Raw SQL: the catalog's current release is the view `catalog_current_releases` (ADR 0036), and
     * what is under test is that view itself rather than anything derived from it.
     */
    private fun pointer(tenantKey: String, catalogKey: String): Map<String, Any?> = jdbi.withHandle<Map<String, Any?>, Exception> { handle ->
        handle.createQuery(
            "SELECT cr.version AS released_version, cr.fingerprint AS released_fingerprint, cr.released_at FROM catalogs c " +
                "LEFT JOIN catalog_current_releases cr ON cr.tenant_key = c.tenant_key AND cr.catalog_id = c.catalog_id WHERE c.tenant_key = :t AND c.catalog_key = :c",
        )
            .bind("t", tenantKey).bind("c", catalogKey)
            .map { rs, _ ->
                mapOf(
                    "released_version" to rs.getString("released_version"),
                    "released_fingerprint" to rs.getString("released_fingerprint"),
                    "released_at" to rs.getObject("released_at"),
                )
            }
            .one()
    }

    private fun releaseFingerprint(tenantKey: String, catalogKey: String, version: String): String = jdbi.withHandle<String, Exception> { handle ->
        handle.createQuery(
            "SELECT fingerprint FROM catalog_versions WHERE state = 'released' AND tenant_key = :t AND catalog_id = ${catalogAt("t", "c")} AND version = :v",
        )
            .bind("t", tenantKey).bindCatalog("c", testCatalog(tenantKey, catalogKey)).bind("v", version)
            .mapTo(String::class.java)
            .one()
    }

    // Every tenant installs the bundled system catalog, and installing records its release, so
    // its revisions are in every tenant. The counts below are about this test's catalog.

    /** The models release [version] of this test's catalog names, by hash. */
    private fun modelsOf(tenantKey: TenantKey, version: String): List<String> = jdbi.withHandle<List<String>, Exception> { handle ->
        handle.createQuery(
            """
            SELECT DISTINCT p.content_hash
            FROM release_resources p JOIN catalogs c ON c.tenant_key = p.tenant_key AND c.catalog_id = p.catalog_id
            WHERE p.tenant_key = :t AND p.version_id IN (SELECT rv.version_id FROM catalog_versions rv WHERE rv.state = 'released' AND rv.version = :v) AND p.resource_type = 'variant' AND c.catalog_key = 'shared-cat'
            """,
        ).bind("t", tenantKey).bind("v", version).mapTo(String::class.java).list()
    }

    /** Which of [hashes] are still stored. */
    private fun storedOf(tenantKey: TenantKey, hashes: List<String>): List<String> = jdbi.withHandle<List<String>, Exception> { handle ->
        handle.createQuery("SELECT content_hash FROM resource_contents WHERE tenant_key = :t AND content_hash IN (<h>)")
            .bind("t", tenantKey).bindList("h", hashes).mapTo(String::class.java).list()
    }

    private fun revisionCount(tenantKey: TenantKey, kind: String? = null): Int = jdbi.withHandle<Int, Exception> { handle ->
        handle.createQuery(
            "SELECT count(*) FROM resource_contents WHERE tenant_key = :t AND content_hash NOT IN (SELECT content_hash FROM release_resources WHERE tenant_key = :t AND catalog_id = (SELECT catalog_id FROM catalogs WHERE tenant_key = :t AND catalog_key = 'system')) AND (:kind IS NULL OR kind = :kind)",
        )
            .bind("t", tenantKey)
            .bind("kind", kind)
            .mapTo(Int::class.java)
            .one()
    }

    private fun entryCount(tenantKey: TenantKey): Int = jdbi.withHandle<Int, Exception> { handle ->
        handle.createQuery("SELECT count(*) FROM release_resources WHERE tenant_key = :t AND catalog_id <> (SELECT catalog_id FROM catalogs WHERE tenant_key = :t AND catalog_key = 'system')")
            .bind("t", tenantKey).mapTo(Int::class.java).one()
    }

    private fun binaryCount(tenantKey: TenantKey): Int = jdbi.withHandle<Int, Exception> { handle ->
        handle.createQuery("SELECT count(*) FROM resource_binaries WHERE tenant_key = :t AND content_hash NOT IN (SELECT content_hash FROM release_resources WHERE tenant_key = :t AND catalog_id = (SELECT catalog_id FROM catalogs WHERE tenant_key = :t AND catalog_key = 'system'))")
            .bind("t", tenantKey).mapTo(Int::class.java).one()
    }

    /**
     * Raw SQL: asserting the release row *survived* means reading it directly. A read query would
     * only tell us what it reports, and what is in question is whether the row is still there.
     */
    private fun releaseRow(tenantKey: String, catalogKey: String, version: String): Map<String, Any?>? = jdbi.withHandle<Map<String, Any?>?, Exception> { handle ->
        handle.createQuery(
            """
                SELECT notes, fingerprint FROM catalog_versions
                WHERE state = 'released' AND tenant_key = :t AND catalog_id = ${catalogAt("t", "c")} AND version = :v
                """,
        )
            .bind("t", tenantKey).bindCatalog("c", testCatalog(tenantKey, catalogKey)).bind("v", version)
            .map { rs, _ ->
                mapOf(
                    "notes" to rs.getString("notes"),
                    "fingerprint" to rs.getString("fingerprint"),
                )
            }
            .findOne()
            .orElse(null)
    }

    private class ReleaseResourceStoreProbe(private val jdbi: Jdbi) {
        fun entryCount(tenantKey: TenantKey, catalogKey: String, version: String): Int = jdbi.withHandle<Int, Exception> { handle ->
            handle.createQuery(
                "SELECT count(*) FROM release_resources WHERE tenant_key = :t AND catalog_id = ${catalogAt("t", "c")} AND version_id IN (SELECT rv.version_id FROM catalog_versions rv WHERE rv.state = 'released' AND rv.version = :v)",
            )
                .bind("t", tenantKey).bindCatalog("c", testCatalog(tenantKey, catalogKey)).bind("v", version)
                .mapTo(Int::class.java)
                .one()
        }
    }
}
