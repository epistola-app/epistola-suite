// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.releases

import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.queries.ListCatalogDependencies
import app.epistola.suite.catalog.releases.ReleaseChannel
import app.epistola.suite.catalog.releases.ReleaseProvenance
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.generation.PrepareDraftRender
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.stencilDocument
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.declares
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withRequiredDataExample
import app.epistola.suite.themes.BlockStylePresets
import app.epistola.suite.themes.commands.CreateTheme
import app.epistola.suite.validation.ValidationException
import app.epistola.template.model.BlockStylePreset
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper

/** A catalog version's own default theme and declared presets (contract ADR 0007). */
class CatalogThemeSettingsTest : IntegrationTestBase() {
    @Autowired
    private lateinit var jdbi: Jdbi

    private val letters = CatalogKey.of("letters")

    private fun lettersIn(name: String): CatalogId {
        val tenant = createTenant(name)
        withMediator { CreateCatalog(tenantKey = tenant.id, id = letters, name = "Letters").execute() }
        return testCatalog(TenantId(tenant.id), letters)
    }

    @Test
    fun `a catalog's default theme is set, read back and cleared`() {
        val catalog = lettersIn("Default Theme")
        withMediator {
            CreateTheme(ThemeId(ThemeKey.of("brand"), catalog), "Brand", catalogVersion = null).execute()

            val set = SetCatalogDefaultTheme(testCatalog(catalog.tenantKey, letters), CatalogDefaultTheme(ThemeKey.of("brand"), testCatalog(catalog.tenantKey, letters)), catalogVersion = null).execute()
            assertThat(set.defaultTheme).isEqualTo(CatalogDefaultTheme(ThemeKey.of("brand"), testCatalog(catalog.tenantKey, letters)))
            assertThat(GetCatalogThemeSettings(testCatalog(catalog.tenantKey, letters), catalogVersion = null).query().defaultTheme?.themeKey).isEqualTo(ThemeKey.of("brand"))

            assertThat(SetCatalogDefaultTheme(testCatalog(catalog.tenantKey, letters), null, catalogVersion = null).execute().defaultTheme).isNull()
        }
    }

    @Test
    fun `a theme of another catalog is declared as a use of it, and a theme that does not exist is refused`() {
        val catalog = lettersIn("Default Theme Elsewhere")
        val shared = CatalogKey.of("shared")
        withMediator {
            CreateCatalog(tenantKey = catalog.tenantKey, id = shared, name = "Shared").execute()
            CreateTheme(ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(catalog.tenantKey), shared)), "Brand", catalogVersion = null).execute()

            declares(testCatalog(catalog.tenantKey, letters), testCatalog(catalog.tenantKey, shared))
            SetCatalogDefaultTheme(testCatalog(catalog.tenantKey, letters), CatalogDefaultTheme(ThemeKey.of("brand"), testCatalog(catalog.tenantKey, shared)), catalogVersion = null).execute()
            assertThat(ListCatalogDependencies(testCatalog(catalog.tenantKey, letters), catalogVersion = null).query().map { it.catalogKey }).contains(shared.value)

            assertThatThrownBy { SetCatalogDefaultTheme(testCatalog(catalog.tenantKey, letters), CatalogDefaultTheme(ThemeKey.of("nope"), testCatalog(catalog.tenantKey, letters)), catalogVersion = null).execute() }
                .isInstanceOf(ValidationException::class.java)
                .hasMessageContaining("does not exist")
        }
    }

    @Test
    fun `a catalog declares its presets, sorted by key, each key once`() {
        val catalog = lettersIn("Presets")
        withMediator {
            val saved = SetCatalogPresets(
                testCatalog(catalog.tenantKey, letters),
                listOf(CatalogPreset("small-print", "Small print"), CatalogPreset("heading-accent", "Heading accent", "For section titles")),
                catalogVersion = null,
            ).execute()
            assertThat(saved.presets.map { it.key }).containsExactly("heading-accent", "small-print")
            assertThat(GetCatalogThemeSettings(testCatalog(catalog.tenantKey, letters), catalogVersion = null).query().presets.first().description).isEqualTo("For section titles")
        }
        assertThatThrownBy { SetCatalogPresets(testCatalog(catalog.tenantKey, letters), listOf(CatalogPreset("a-b", "One"), CatalogPreset("a-b", "Two")), catalogVersion = null) }
            .isInstanceOf(ValidationException::class.java)
        for (bad in listOf(CatalogPreset("Not A Key", "Bad"), CatalogPreset("a".repeat(51), "Too long"), CatalogPreset("nameless", " "))) {
            assertThatThrownBy { SetCatalogPresets(testCatalog(catalog.tenantKey, letters), listOf(bad), catalogVersion = null) }.isInstanceOf(ValidationException::class.java)
            assertThatThrownBy { DeclareCatalogPreset(testCatalog(catalog.tenantKey, letters), bad, catalogVersion = null) }.isInstanceOf(ValidationException::class.java)
        }
    }

    /** A template of [catalog] called [name] with a block that names [preset], or none. */
    private fun templateUsing(catalog: CatalogId, name: String, preset: String?) {
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of(name.lowercase()), catalog))
        CreateDocumentTemplate(variant.templateId, name, catalogVersion = null).execute()
        val document = stencilDocument {
            text("line", "Hello")
            build("line")
        }
        UpdateVariantContent(variant, document.copy(nodes = document.nodes.mapValues { (id, node) -> if (id == "line") node.copy(stylePreset = preset) else node }), catalogVersion = null).execute()
    }

    @Test
    fun `the first preset a catalog declares brings the ones already in use, so its content can still be saved`() {
        val catalog = lettersIn("First Preset")
        withMediator {
            CreateTheme(ThemeId(ThemeKey.of("brand"), catalog), "Brand", blockStylePresets = BlockStylePresets.of("muted" to BlockStylePreset("Muted text", mapOf("color" to "#666666"))), catalogVersion = null).execute()
            templateUsing(catalog, "Invoice", "small-print")

            val available = DeclareCatalogPreset(catalog, CatalogPreset("callout", "Callout"), catalogVersion = null).execute()

            assertThat(available.map { it.key to it.name }).containsExactly("callout" to "Callout", "muted" to "Muted text", "small-print" to "small-print")
            templateUsing(catalog, "Reminder", "small-print")

            // Only the first does: from then on the list is what its author makes it.
            SetCatalogPresets(catalog, listOf(CatalogPreset("callout", "Callout")), catalogVersion = null).execute()
            assertThat(DeclareCatalogPreset(catalog, CatalogPreset("quote", "Quote"), catalogVersion = null).execute().map { it.key }).containsExactly("callout", "quote")
            assertThatThrownBy { DeclareCatalogPreset(catalog, CatalogPreset("quote", "Again"), catalogVersion = null).execute() }
                .isInstanceOf(ValidationException::class.java).hasMessageContaining("already has a preset 'quote'")
        }
    }

    @Test
    fun `a preset another catalog declares does not hold back a catalog without a list of its own`() {
        val catalog = lettersIn("Preset Elsewhere")
        val brand = testCatalog(catalog.tenantKey, CatalogKey.of("brand"))
        withMediator {
            CreateCatalog(tenantKey = catalog.tenantKey, id = brand.key, name = "Brand").execute()
            declares(catalog, brand)
            CreateTheme(ThemeId(ThemeKey.of("house"), catalog), "House", blockStylePresets = BlockStylePresets.of("muted" to BlockStylePreset("Muted text", mapOf("color" to "#666666"))), catalogVersion = null).execute()
            templateUsing(catalog, "Invoice", "muted")

            DeclareCatalogPreset(brand, CatalogPreset("callout", "Callout"), catalogVersion = null).execute()

            templateUsing(catalog, "Reminder", "muted")
            templateUsing(catalog, "Notice", "callout")
        }
    }

    @Test
    fun `the first preset of a catalog brings the ones in use that no dependency declares, and then the check holds`() {
        val catalog = lettersIn("First Preset Of Its Own")
        val brand = testCatalog(catalog.tenantKey, CatalogKey.of("brand"))
        withMediator {
            CreateCatalog(tenantKey = catalog.tenantKey, id = brand.key, name = "Brand").execute()
            SetCatalogPresets(brand, listOf(CatalogPreset("callout", "Callout"), CatalogPreset("accent", "Accent")), catalogVersion = null).execute()
            declares(catalog, brand)
            templateUsing(catalog, "Notice", "callout")
            // As one saved before `brand` had a list.
            CreateTheme(ThemeId(ThemeKey.of("house"), catalog), "House", blockStylePresets = BlockStylePresets.of("muted" to BlockStylePreset("Muted text", mapOf("color" to "#666666"))), catalogVersion = null).execute()

            val available = DeclareCatalogPreset(catalog, CatalogPreset("quote", "Quote"), catalogVersion = null).execute()

            // `callout` stays the dependency's, under its name.
            assertThat(available.map { Triple(it.key, it.name, it.catalogKey.value) }).containsExactly(
                Triple("muted", "Muted text", "letters"),
                Triple("quote", "Quote", "letters"),
                Triple("accent", "Accent", "brand"),
                Triple("callout", "Callout", "brand"),
            )
            listOf("muted", "quote", "accent", "callout").forEach { templateUsing(catalog, "With $it".replace(' ', '-'), it) }
            assertThatThrownBy { templateUsing(catalog, "Other", "bogus") }
                .isInstanceOf(ValidationException::class.java).hasMessageContaining("'bogus' is not one of this catalog's presets")
        }
    }

    @Test
    fun `a preset in use under a key no catalog can declare is named, not left to break the next save`() {
        val catalog = lettersIn("Undeclarable Preset")
        withMediator {
            templateUsing(catalog, "Invoice", "Small Print")

            assertThatThrownBy { DeclareCatalogPreset(catalog, CatalogPreset("callout", "Callout"), catalogVersion = null).execute() }
                .isInstanceOf(ValidationException::class.java).hasMessageContaining("'Small Print'")
            assertThat(GetAvailablePresets(catalog, catalogVersion = null).query()).isEmpty()
        }
    }

    @Test
    fun `presets the 1_x upgrade kept that no catalog can declare are still read, and can be replaced`() {
        val catalog = lettersIn("Kept Presets")
        keepPresets(catalog, """[{"key": "Small Print", "name": "Small Print", "description": null}, {"key": "muted", "name": "", "description": null}]""")
        withMediator {
            assertThat(GetAvailablePresets(catalog, catalogVersion = null).query().map { it.key }).containsExactly("Small Print", "muted")

            assertThatThrownBy { SetCatalogPresets(catalog, GetCatalogThemeSettings(catalog, catalogVersion = null).query().presets, catalogVersion = null).execute() }
                .isInstanceOf(ValidationException::class.java).hasMessageContaining("'Small Print'")
            assertThat(SetCatalogPresets(catalog, listOf(CatalogPreset("small-print", "Small Print")), catalogVersion = null).execute().presets.map { it.key }).containsExactly("small-print")
        }
    }

    /** Gives [catalog] the presets [json]. No command stores such ones; the 1.x upgrade copied them from the themes as they were. */
    private fun keepPresets(catalog: CatalogId, json: String) = jdbi.useHandle<Exception> { handle ->
        handle.createUpdate("UPDATE catalog_versions SET presets = CAST(:presets AS JSONB) WHERE tenant_key = :t AND version_id = (SELECT next_version_id FROM catalogs WHERE tenant_key = :t AND catalog_key = :key)")
            .bind("presets", json)
            .bind("t", catalog.tenantKey)
            .bind("key", catalog.key)
            .execute()
    }

    @Test
    fun `a preset kept from 1_x that a dependency declares does not hold back the first preset of a catalog`() {
        val catalog = lettersIn("First Preset Beside Kept Ones")
        val brand = testCatalog(catalog.tenantKey, CatalogKey.of("brand"))
        withMediator {
            CreateCatalog(tenantKey = catalog.tenantKey, id = brand.key, name = "Brand").execute()
            declares(catalog, brand)
            keepPresets(brand, """[{"key": "Small Print", "name": "Small Print", "description": null}]""")
            templateUsing(catalog, "Invoice", "Small Print")

            DeclareCatalogPreset(catalog, CatalogPreset("callout", "Callout"), catalogVersion = null).execute()

            // Its blocks still name a preset that is available to them.
            templateUsing(catalog, "Reminder", "Small Print")
        }
    }

    @Test
    fun `the use of a preset is that of its catalog and of the catalogs that depend on it`() {
        val catalog = lettersIn("Preset Usage")
        val invoices = testCatalog(catalog.tenantKey, CatalogKey.of("invoices"))
        val other = testCatalog(catalog.tenantKey, CatalogKey.of("other"))
        withMediator {
            listOf(invoices, other).forEach { CreateCatalog(tenantKey = catalog.tenantKey, id = it.key, name = it.key.value).execute() }
            SetCatalogPresets(catalog, listOf(CatalogPreset("callout", "Callout")), catalogVersion = null).execute()
            declares(invoices, catalog)
            templateUsing(catalog, "Letter", "callout")
            templateUsing(catalog, "Plain", null)
            templateUsing(invoices, "Invoice", "callout")
            // Has a preset of the same key, which is another one.
            templateUsing(other, "Elsewhere", "callout")

            assertThat(GetPresetUsage(catalog, catalogVersion = null).query()).isEqualTo(
                mapOf("callout" to listOf(PresetUser("template", "Invoice", "invoices"), PresetUser("template", "Letter", "letters"))),
            )
        }
    }

    @Test
    fun `the available presets are the catalog's own, then its dependencies', each key once`() {
        val catalog = lettersIn("Available Presets")
        val shared = CatalogKey.of("shared")
        withMediator {
            CreateCatalog(tenantKey = catalog.tenantKey, id = shared, name = "Shared").execute()
            CreateTheme(ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(catalog.tenantKey), shared)), "Brand", catalogVersion = null).execute()
            SetCatalogPresets(testCatalog(catalog.tenantKey, shared), listOf(CatalogPreset("accent", "Shared accent"), CatalogPreset("small-print", "Small print")), catalogVersion = null).execute()
            SetCatalogPresets(testCatalog(catalog.tenantKey, letters), listOf(CatalogPreset("accent", "Letters accent")), catalogVersion = null).execute()
            // Using the shared theme makes letters depend on shared.
            declares(testCatalog(catalog.tenantKey, letters), testCatalog(catalog.tenantKey, shared))
            SetCatalogDefaultTheme(testCatalog(catalog.tenantKey, letters), CatalogDefaultTheme(ThemeKey.of("brand"), testCatalog(catalog.tenantKey, shared)), catalogVersion = null).execute()

            val available = GetAvailablePresets(testCatalog(catalog.tenantKey, letters), catalogVersion = null).query()

            assertThat(available.map { it.key to it.name }).containsExactly("accent" to "Letters accent", "small-print" to "Small print")
            assertThat(available.last().catalogKey).isEqualTo(shared)
        }
    }

    @Test
    fun `once a catalog declares presets, saving a block that names another one is refused`() {
        val catalog = lettersIn("Preset Use")
        val template = TemplateId(TemplateKey.of("invoice"), catalog)
        val variant = app.epistola.suite.common.ids.VariantId(VariantKey.INITIAL, template)
        fun withPreset(preset: String) = app.epistola.suite.testing.TestTemplateBuilder.buildMinimal(name = "Invoice").let { doc ->
            doc.copy(nodes = doc.nodes.mapValues { (_, node) -> node.copy(stylePreset = preset) })
        }
        withMediator {
            CreateDocumentTemplate(template, "Invoice", catalogVersion = null).execute().withRequiredDataExample()

            // Nothing declared: not checked, as before.
            app.epistola.suite.templates.commands.variants.UpdateVariantContent(variant, withPreset("anything"), catalogVersion = null).execute()

            SetCatalogPresets(testCatalog(catalog.tenantKey, letters), listOf(CatalogPreset("accent", "Accent")), catalogVersion = null).execute()
            app.epistola.suite.templates.commands.variants.UpdateVariantContent(variant, withPreset("accent"), catalogVersion = null).execute()
            assertThatThrownBy { app.epistola.suite.templates.commands.variants.UpdateVariantContent(variant, withPreset("bogus"), catalogVersion = null).execute() }
                .isInstanceOf(ValidationException::class.java)
                .hasMessageContaining("'bogus' is not one of this catalog's presets")
        }
    }

    @Test
    fun `a published version carries its theme settings through export and import`() {
        val catalog = lettersIn("Theme Settings Export")
        val zip = withMediator {
            CreateTheme(ThemeId(ThemeKey.of("brand"), catalog), "Brand", blockStylePresets = null, catalogVersion = null).execute()
            CreateDocumentTemplate(TemplateId(TemplateKey.of("invoice"), catalog), "Invoice", catalogVersion = null).execute().withRequiredDataExample()
            SetCatalogDefaultTheme(testCatalog(catalog.tenantKey, letters), CatalogDefaultTheme(ThemeKey.of("brand"), testCatalog(catalog.tenantKey, letters)), catalogVersion = null).execute()
            SetCatalogPresets(testCatalog(catalog.tenantKey, letters), listOf(CatalogPreset("accent", "Accent", "For titles")), catalogVersion = null).execute()
            app.epistola.suite.catalog.commands.MarkCatalogReady(testCatalog(catalog.tenantKey, letters), catalogVersion = null).execute()
            app.epistola.suite.catalog.commands.ReleaseCatalogDraft(testCatalog(catalog.tenantKey, letters), "1.0.0", catalogVersion = null).execute()

            assertThat(GetReleasedThemeSettings(testCatalog(catalog.tenantKey, letters), "1.0.0").query().defaultTheme?.themeKey).isEqualTo(ThemeKey.of("brand"))
            app.epistola.suite.catalog.commands.ExportCatalogZip(testCatalog(catalog.tenantKey, letters)).execute().zipBytes
        }

        val other = createTenant("Theme Settings Import")
        val imported = withMediator {
            app.epistola.suite.catalog.commands.ImportCatalogZip(other.id, zip, provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute()
            GetCatalogThemeSettings(testCatalog(other.id, letters), catalogVersion = null).query()
        }

        assertThat(imported.defaultTheme).isEqualTo(CatalogDefaultTheme(ThemeKey.of("brand"), testCatalog(other.id, letters)))
        assertThat(imported.presets).containsExactly(CatalogPreset("accent", "Accent", "For titles"))
    }

    @Test
    fun `a theme's spacing unit travels with its release through export and import`() {
        val catalog = lettersIn("Spacing Unit Export")
        val zip = withMediator {
            CreateTheme(ThemeId(ThemeKey.of("airy"), catalog), "Airy", spacingUnit = 8f, catalogVersion = null).execute()
            app.epistola.suite.catalog.commands.MarkCatalogReady(testCatalog(catalog.tenantKey, letters), catalogVersion = null).execute()
            app.epistola.suite.catalog.commands.ReleaseCatalogDraft(testCatalog(catalog.tenantKey, letters), "1.0.0", catalogVersion = null).execute()
            app.epistola.suite.catalog.commands.ExportCatalogZip(testCatalog(catalog.tenantKey, letters), "1.0.0").execute().zipBytes
        }

        val other = createTenant("Spacing Unit Import")
        val imported = withMediator {
            app.epistola.suite.catalog.commands.ImportCatalogZip(other.id, zip, provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute()
            app.epistola.suite.themes.queries.GetTheme(ThemeId(ThemeKey.of("airy"), testCatalog(TenantId(other.id), letters)), catalogVersion = null).query()
        }

        assertThat(imported?.spacingUnit as Any?).`as`("the imported theme's spacing unit").isEqualTo(8f)
    }

    @Test
    fun `parallel work starts with the theme settings of the version it copies`() {
        val catalog = lettersIn("Theme Settings Parallel")
        withMediator {
            CreateTheme(ThemeId(ThemeKey.of("brand"), catalog), "Brand", catalogVersion = null).execute()
            SetCatalogDefaultTheme(testCatalog(catalog.tenantKey, letters), CatalogDefaultTheme(ThemeKey.of("brand"), testCatalog(catalog.tenantKey, letters)), catalogVersion = null).execute()
            SetCatalogPresets(testCatalog(catalog.tenantKey, letters), listOf(CatalogPreset("accent", "Accent")), catalogVersion = null).execute()
            app.epistola.suite.catalog.commands.MarkCatalogReady(testCatalog(catalog.tenantKey, letters), catalogVersion = null).execute()
            app.epistola.suite.catalog.commands.ReleaseCatalogDraft(testCatalog(catalog.tenantKey, letters), "1.0.0", catalogVersion = null).execute()

            val fromRelease = requireNotNull(CreateCatalogDraft(testCatalog(catalog.tenantKey, letters), "From release").execute().versionId)
            val fromNext = requireNotNull(CreateCatalogDraft(testCatalog(catalog.tenantKey, letters), "From next", from = "next").execute().versionId)

            for (work in listOf(fromRelease, fromNext)) {
                val settings = GetCatalogThemeSettings(testCatalog(catalog.tenantKey, letters), CatalogReleaseRef(testCatalog(catalog.tenantKey, letters), DraftRef.Id(work))).query()
                assertThat(settings.defaultTheme?.themeKey).`as`(work).isEqualTo(ThemeKey.of("brand"))
                assertThat(settings.presets.map { it.key }).`as`(work).containsExactly("accent")
            }
        }
    }

    @Test
    fun `a theme the version still uses is not deleted`() {
        val catalog = lettersIn("Theme Delete In Use")
        val brand = ThemeId(ThemeKey.of("brand"), catalog)
        val invoice = TemplateId(TemplateKey.of("invoice"), catalog)
        withMediator {
            CreateTheme(brand, "Brand", catalogVersion = null).execute()
            CreateTheme(ThemeId(ThemeKey.of("spare"), catalog), "Spare", catalogVersion = null).execute()
            CreateDocumentTemplate(invoice, "Invoice", catalogVersion = null).execute().withRequiredDataExample()

            SetCatalogDefaultTheme(testCatalog(catalog.tenantKey, letters), CatalogDefaultTheme(brand.key, testCatalog(catalog.tenantKey, letters)), catalogVersion = null).execute()
            assertThatThrownBy { app.epistola.suite.themes.commands.DeleteTheme(brand, catalogVersion = null).execute() }
                .isInstanceOf(app.epistola.suite.themes.ThemeInUseException::class.java)
                .hasMessageContaining("the catalog's default theme")

            SetCatalogDefaultTheme(testCatalog(catalog.tenantKey, letters), null, catalogVersion = null).execute()
            app.epistola.suite.templates.commands.UpdateDocumentTemplate(invoice, themeId = brand.key, themeCatalog = testCatalog(invoice.tenantKey, letters), catalogVersion = null).execute()
            assertThatThrownBy { app.epistola.suite.themes.commands.DeleteTheme(brand, catalogVersion = null).execute() }
                .isInstanceOf(app.epistola.suite.themes.ThemeInUseException::class.java)
                .hasMessageContaining("template invoice")

            assertThat(app.epistola.suite.themes.commands.DeleteTheme(ThemeId(ThemeKey.of("spare"), catalog), catalogVersion = null).execute()).`as`("one nothing uses").isTrue
        }
    }

    @Test
    fun `a draft renders a template that names no theme with the catalog's default theme`() {
        val catalog = lettersIn("Default Theme Render")
        val template = TemplateId(TemplateKey.of("invoice"), catalog)
        val prepared = withMediator {
            CreateTheme(ThemeId(ThemeKey.of("brand"), catalog), "Brand", documentStyles = mapOf("color" to "#ff0000"), catalogVersion = null).execute()
            CreateDocumentTemplate(template, "Invoice", catalogVersion = null).execute().withRequiredDataExample()
            SetCatalogDefaultTheme(testCatalog(catalog.tenantKey, letters), CatalogDefaultTheme(ThemeKey.of("brand"), testCatalog(catalog.tenantKey, letters)), catalogVersion = null).execute()

            PrepareDraftRender(
                catalog = testCatalog(catalog.tenantKey, letters),
                templateId = template.key,
                variantId = VariantKey.INITIAL,
                data = ObjectMapper().createObjectNode(),
                catalogVersion = CatalogReleaseRef(testCatalog(catalog.tenantKey, letters), DraftRef.Next),
            ).query()
        }

        assertThat(prepared.theme.documentStyles).containsEntry("color", "#ff0000")
    }
}
