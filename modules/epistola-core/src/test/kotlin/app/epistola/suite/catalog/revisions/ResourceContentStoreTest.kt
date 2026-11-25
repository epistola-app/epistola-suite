// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.revisions

import app.epistola.suite.assets.AssetMediaType
import app.epistola.suite.assets.commands.DeleteAsset
import app.epistola.suite.assets.commands.UploadAsset
import app.epistola.suite.catalog.commands.CreateCatalog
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
import app.epistola.suite.common.sha256Hex
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.storage.AssetContentStore
import app.epistola.suite.storage.backdateAssetBlob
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
import app.epistola.suite.themes.commands.UpdateTheme
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/**
 * [ResourceContentStore] retains the content behind a release, so that a release is content and
 * not only a fingerprint — and so the content sweep can no longer take it away.
 */
class ResourceContentStoreTest : IntegrationTestBase() {

    @Autowired
    private lateinit var jdbi: Jdbi

    @Autowired
    private lateinit var assetContentStore: AssetContentStore

    @Autowired
    private lateinit var collector: ResourceContentCollector

    @Test
    fun `releasing retains a revision for every resource`() {
        val catalog = authoredCatalog("rev-all")

        withMediator {
            CreateTheme(id = ThemeId(ThemeKey.of("th1"), catalog), name = "T1", catalogVersion = null).execute()
            CreateTheme(id = ThemeId(ThemeKey.of("th2"), catalog), name = "T2", catalogVersion = null).execute()

            // The draft stores its themes as JSON already (ADR 0033), the same content a release keeps.
            assertThat(revisionCount(catalog.tenantKey)).isEqualTo(2)
            MarkCatalogReady(testCatalog(catalog.tenantKey, catalog.key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(catalog.tenantKey, catalog.key), version = "1.0.0", catalogVersion = null).execute()
        }

        assertThat(revisionKinds(catalog.tenantKey)).`as`("releasing them stores nothing new").containsExactly("theme", "theme")
    }

    @Test
    fun `re-releasing unchanged content writes nothing, and one edit writes one revision`() {
        val catalog = authoredCatalog("rev-dedup")

        withMediator {
            CreateTheme(id = ThemeId(ThemeKey.of("edited"), catalog), name = "Edited", catalogVersion = null).execute()
            CreateTheme(id = ThemeId(ThemeKey.of("untouched"), catalog), name = "Untouched", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(catalog.tenantKey, catalog.key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(catalog.tenantKey, catalog.key), version = "1.0.0", catalogVersion = null).execute()
        }
        val afterFirst = revisionCount(catalog.tenantKey)
        assertThat(afterFirst).isEqualTo(2)

        withMediator {
            // Identical content: content-addressed, so there is nothing new to store.
            MarkCatalogReady(testCatalog(catalog.tenantKey, catalog.key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(catalog.tenantKey, catalog.key), version = "1.0.1", catalogVersion = null).execute()
        }
        assertThat(revisionCount(catalog.tenantKey)).isEqualTo(afterFirst)

        withMediator {
            UpdateTheme(id = ThemeId(ThemeKey.of("edited"), catalog), name = "Edited again", catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(catalog.tenantKey, catalog.key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(catalog.tenantKey, catalog.key), version = "1.1.0", catalogVersion = null).execute()
        }
        assertThat(revisionCount(catalog.tenantKey))
            .`as`("the edited theme is one new payload; the untouched one is reused")
            .isEqualTo(afterFirst + 1)
    }

    @Test
    fun `the same content digests the same in another tenant`() {
        val first = authoredCatalog("rev-det-a")
        val second = authoredCatalog("rev-det-b")

        for (catalog in listOf(first, second)) {
            withMediator {
                CreateTheme(id = ThemeId(ThemeKey.of("shared"), catalog), name = "Shared", catalogVersion = null).execute()
                MarkCatalogReady(testCatalog(catalog.tenantKey, catalog.key), catalogVersion = null).execute()
                ReleaseCatalogDraft(catalog = testCatalog(catalog.tenantKey, catalog.key), version = "1.0.0", catalogVersion = null).execute()
            }
        }

        // Deliberately not shared across tenants — stored twice — but the same content, so the
        // same identity. A digest that depended on anything but the content would differ here.
        assertThat(digests(first.tenantKey)).isEqualTo(digests(second.tenantKey))
    }

    @Test
    fun `a template's variant model is a revision of its own`() {
        val catalog = authoredCatalog("rev-template")

        withMediator {
            val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("invoice"), catalog))
            CreateDocumentTemplate(variant.templateId, "Invoice", catalogVersion = null).execute().withRequiredDataExample()
            UpdateVariantContent(variant, emptyTemplate(), catalogVersion = null).execute()
            MarkVariantReady(variant, catalogVersion = null).execute()

            MarkCatalogReady(testCatalog(catalog.tenantKey, catalog.key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(catalog.tenantKey, catalog.key), version = "1.0.0", catalogVersion = null).execute()
        }

        assertThat(revisionKinds(catalog.tenantKey)).contains(app.epistola.suite.catalog.revisions.VariantRows.TYPE, "template")
        // The model lives in its variant's content, and the template's does not carry it — which is
        // what stops one variant's edit rewriting all of them.
        assertThat(templatePayload(catalog.tenantKey)).doesNotContain("templateModel")
    }

    @Test
    fun `bytes a release retained survive the image being deleted and the sweep running`() {
        val catalog = authoredCatalog("rev-roots")
        val content = TestImages.uniquePng()
        val hash = sha256Hex(content)

        val assetId = withMediator {
            val id = UploadAsset(
                catalog = testCatalog(catalog.tenantKey, catalog.key),
                name = "held.png",
                mediaType = AssetMediaType.PNG,
                content = content,
                width = 1,
                height = 1,
                catalogVersion = null,
            ).execute().id
            MarkCatalogReady(testCatalog(catalog.tenantKey, catalog.key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(catalog.tenantKey, catalog.key), version = "1.0.0", catalogVersion = null).execute()
            id
        }

        assertThat(binaryHashes(catalog.tenantKey))
            .`as`("the release recorded which bytes it needs")
            .contains(hash)

        withMediator { DeleteAsset(catalog.tenantKey, assetId, catalogVersion = null).execute() }
        jdbi.backdateAssetBlob(hash)
        collector.collectAll()

        assertThat(assetContentStore.exists(hash))
            .`as`("no live asset points at these bytes, but a release still names them")
            .isTrue()
    }

    @Test
    fun `the schema refuses to delete bytes a revision needs, whatever the sweep does`() {
        val catalog = authoredCatalog("rev-fk")
        val content = TestImages.uniquePng()
        val hash = sha256Hex(content)

        withMediator {
            UploadAsset(
                catalog = testCatalog(catalog.tenantKey, catalog.key),
                name = "held.png",
                mediaType = AssetMediaType.PNG,
                content = content,
                width = 1,
                height = 1,
                catalogVersion = null,
            ).execute()
            MarkCatalogReady(testCatalog(catalog.tenantKey, catalog.key), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(catalog.tenantKey, catalog.key), version = "1.0.0", catalogVersion = null).execute()
        }

        // The collector's reachability rule is one thing that keeps these bytes; the foreign key is
        // another, and it holds even if that rule is ever wrong. Deleting directly is the only way
        // to ask the schema the question, since no command will.
        assertThatThrownBy {
            jdbi.useHandle<Exception> { handle ->
                handle.createUpdate("DELETE FROM asset_content WHERE content_hash = :h")
                    .bind("h", hash)
                    .execute()
            }
        }.hasMessageContaining("fk_resource_binaries_binary")
    }

    private fun emptyTemplate(): TemplateDocument = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf("root" to Node(id = "root", type = "root")),
        slots = emptyMap(),
        themeRef = ThemeRef.Inherit,
    )

    private fun authoredCatalog(slug: String): CatalogId {
        val tenant = createTenant(slug)
        val catalogKey = CatalogKey.of(slug)
        withMediator { CreateCatalog(tenantKey = tenant.id, id = catalogKey, name = slug).execute() }
        return testCatalog(TenantId(tenant.id), catalogKey)
    }

    // Every tenant installs the bundled system catalog, and installing records its release, so
    // its revisions are in every tenant. The counts below are about this test's catalog.
    private fun revisionCount(tenant: TenantKey): Int = jdbi.withHandle<Int, Exception> { handle ->
        handle.createQuery("SELECT count(*) FROM resource_contents WHERE tenant_key = :t AND content_hash NOT IN (SELECT content_hash FROM release_resources WHERE tenant_key = :t AND catalog_id = (SELECT catalog_id FROM catalogs WHERE tenant_key = :t AND catalog_key = 'system'))")
            .bind("t", tenant).mapTo(Int::class.java).one()
    }

    private fun revisionKinds(tenant: TenantKey): List<String> = jdbi.withHandle<List<String>, Exception> { handle ->
        handle.createQuery("SELECT kind FROM resource_contents WHERE tenant_key = :t AND content_hash NOT IN (SELECT content_hash FROM release_resources WHERE tenant_key = :t AND catalog_id = (SELECT catalog_id FROM catalogs WHERE tenant_key = :t AND catalog_key = 'system')) ORDER BY kind")
            .bind("t", tenant).mapTo(String::class.java).list()
    }

    private fun digests(tenant: TenantKey): List<String> = jdbi.withHandle<List<String>, Exception> { handle ->
        handle.createQuery("SELECT content_hash FROM resource_contents WHERE tenant_key = :t AND content_hash NOT IN (SELECT content_hash FROM release_resources WHERE tenant_key = :t AND catalog_id = (SELECT catalog_id FROM catalogs WHERE tenant_key = :t AND catalog_key = 'system')) ORDER BY content_hash")
            .bind("t", tenant).mapTo(String::class.java).list()
    }

    private fun templatePayload(tenant: TenantKey): String = jdbi.withHandle<String, Exception> { handle ->
        handle.createQuery("SELECT payload::text FROM resource_contents WHERE tenant_key = :t AND kind = 'template' AND content_hash IN (SELECT content_hash FROM release_resources WHERE tenant_key = :t AND NOT release_resource_is_draft(tenant_key, version_id) AND resource_type = 'template')")
            .bind("t", tenant).mapTo(String::class.java).one()
    }

    private fun binaryHashes(tenant: TenantKey): List<String> = jdbi.withHandle<List<String>, Exception> { handle ->
        handle.createQuery("SELECT binary_hash FROM resource_binaries WHERE tenant_key = :t AND content_hash NOT IN (SELECT content_hash FROM release_resources WHERE tenant_key = :t AND catalog_id = (SELECT catalog_id FROM catalogs WHERE tenant_key = :t AND catalog_key = 'system'))")
            .bind("t", tenant).mapTo(String::class.java).list()
    }
}
