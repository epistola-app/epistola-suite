// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.catalog.protocol.CatalogThemeRef
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.declareDependency
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.DraftRef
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
import app.epistola.suite.fonts.commands.ImportFont
import app.epistola.suite.fonts.commands.ImportFontVariant
import app.epistola.suite.fonts.fontFamilyResolver
import app.epistola.suite.fonts.model.FontKind
import app.epistola.suite.generation.PrepareDraftRender
import app.epistola.suite.generation.release.ReleaseRef
import app.epistola.suite.generation.release.ReleaseRenderSource
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.UpdateDocumentTemplate
import app.epistola.suite.templates.commands.variants.MarkVariantReady
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withRequiredDataExample
import app.epistola.suite.themes.commands.CreateTheme
import app.epistola.suite.themes.commands.DeleteTheme
import app.epistola.suite.themes.commands.ImportTheme
import app.epistola.suite.themes.commands.UpdateTheme
import app.epistola.suite.themes.queries.GetResolvedTheme
import app.epistola.suite.themes.queries.GetTheme
import app.epistola.suite.themes.queries.GetThemeUsagePage
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import app.epistola.template.model.BlockStylePreset
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.SoftAssertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.node.JsonNodeFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Themes that inherit from other themes (contract ADR 0015), as the suite stores, checks and renders them. How
 * the values merge is the contract's, and tested there; here each test shows where a base is read from.
 */
class ThemeInheritanceTest : IntegrationTestBase() {
    @Autowired
    private lateinit var source: ReleaseRenderSource

    @Autowired
    private lateinit var jdbi: org.jdbi.v3.core.Jdbi

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Test
    fun `a theme is stored with only what it sets, and renders with what it inherits`() {
        val letters = catalog("inherit-own", "letters")
        withMediator {
            theme(letters, "house", mapOf("color" to "#111111", "fontSize" to "10pt"), presets = BlockStylePresets.of("title" to BlockStylePreset("Title", mapOf("color" to "#111111"))))
            theme(letters, "parks", mapOf("color" to "#1f5130"), base = CatalogThemeRef("house"))
        }

        val stored = withMediator { GetTheme(id(letters, "parks"), catalogVersion = null).query() }!!
        assertThat(stored.documentStyles).isEqualTo(mapOf("color" to "#1f5130"))
        assertThat(stored.inheritsFrom).containsExactly(CatalogThemeRef("house", "letters"))

        template(letters, "parks", letters)
        val draft = prepared(letters).theme
        assertThat(draft.documentStyles).isEqualTo(mapOf("color" to "#1f5130", "fontSize" to "10pt"))
        assertThat(draft.blockStylePresets).containsKey("title")

        release(letters, "1.0.0")
        val released = released(letters, "1.0.0").resolvedTheme
        assertThat(released.documentStyles).isEqualTo(draft.documentStyles)
        assertThat(released.blockStylePresets).isEqualTo(draft.blockStylePresets)
    }

    @Test
    fun `of several bases the later one wins, in the order they are given, in a draft and in its release`() {
        val brand = catalog("inherit-several", "brand")
        withMediator { theme(brand, "house", mapOf("color" to "#111111", "fontSize" to "10pt", "lineHeight" to 1.4)) }
        release(brand, "1.0.0")
        val letters = catalogIn(brand.tenantKey, "letters")
        val bases = listOf(CatalogThemeRef("house", "brand"), CatalogThemeRef("forms", "letters"))
        withMediator {
            declareDependency(brand.tenantKey, letters.key, on = brand.key)
            theme(letters, "forms", mapOf("fontSize" to "9pt"))
            CreateTheme(id(letters, "parks"), "Parks", documentStyles = mapOf("color" to "#1f5130"), inheritsFrom = bases, catalogVersion = null).execute()
        }
        template(letters, "parks", letters)

        assertThat(withMediator { GetTheme(id(letters, "parks"), catalogVersion = null).query() }!!.inheritsFrom).isEqualTo(bases)
        assertThat(prepared(letters).theme.documentStyles).isEqualTo(mapOf("color" to "#1f5130", "fontSize" to "9pt", "lineHeight" to 1.4))
        withMediator {
            // Each of the bases holds on to its theme, not only the first.
            assertThatThrownBy { DeleteTheme(id(letters, "forms"), catalogVersion = null).execute() }.isInstanceOf(ThemeInUseException::class.java)
            assertThat(GetThemeUsagePage(id(letters, "forms"), catalogVersion = null).query().items.map { it.throughTheme }).containsExactly("Parks")
            assertThat(GetThemeUsagePage(id(brand, "house"), catalogVersion = null).query().items.map { it.throughTheme }).containsExactly("Parks")
            UpdateTheme(id(letters, "parks"), inheritsFrom = bases.reversed(), catalogVersion = null).execute()
        }
        val reversed = mapOf("color" to "#1f5130", "fontSize" to "10pt", "lineHeight" to 1.4)
        assertThat(prepared(letters).theme.documentStyles).isEqualTo(reversed)

        release(letters, "1.0.0")
        assertThat(released(letters, "1.0.0").resolvedTheme.documentStyles).isEqualTo(reversed)
    }

    @Test
    fun `a theme that inherits from none is stored as before`() {
        val letters = catalog("inherit-none", "letters")
        withMediator { theme(letters, "house", mapOf("color" to "#111111")) }
        val stored = jdbi.withHandle<String, Exception> { handle ->
            handle.createQuery("SELECT payload::text FROM version_themes WHERE tenant_key = :t AND id = 'house'").bind("t", letters.tenantKey).mapTo(String::class.java).one()
        }
        assertThat(stored).doesNotContain("inheritsFrom")
    }

    @Test
    fun `a base of another catalog is the one of the release that is pinned`() {
        val brand = catalog("inherit-pinned", "brand")
        withMediator { theme(brand, "house", mapOf("color" to "#111111", "fontSize" to "10pt")) }
        release(brand, "1.0.0")
        val letters = catalogIn(brand.tenantKey, "letters")
        withMediator {
            declareDependency(brand.tenantKey, letters.key, on = brand.key)
            theme(letters, "parks", mapOf("color" to "#1f5130"), base = CatalogThemeRef("house", "brand"))
            UpdateTheme(id(brand, "house"), documentStyles = mapOf("fontSize" to "20pt"), catalogVersion = null).execute()
        }
        template(letters, "parks", letters)
        val expected = mapOf("color" to "#1f5130", "fontSize" to "10pt")
        assertThat(prepared(letters).theme.documentStyles).isEqualTo(expected)

        release(letters, "1.0.0")
        release(brand, "2.0.0")
        assertThat(released(letters, "1.0.0").resolvedTheme.documentStyles).isEqualTo(expected)
    }

    @Test
    fun `an inherited font is read from the catalog of the theme that set it`() {
        // The same font key in both catalogs, so that reading it from the wrong one shows.
        val brand = catalog("inherit-font", "brand")
        val brandFont = bytes("epistola/catalogs/system/binaries/fonts/inter/inter-Regular.ttf")
        val lettersFont = bytes("epistola/catalogs/system/binaries/fonts/inter/inter-Bold.ttf")
        withMediator {
            font(brand, "corporate", brandFont)
            theme(brand, "house", mapOf("fontFamily" to mapOf("key" to "corporate")))
        }
        release(brand, "1.0.0")
        val letters = catalogIn(brand.tenantKey, "letters")
        withMediator {
            font(letters, "corporate", lettersFont)
            declareDependency(brand.tenantKey, letters.key, on = brand.key)
            theme(letters, "parks", mapOf("color" to "#1f5130"), base = CatalogThemeRef("house", "brand"))
        }
        template(letters, "parks", letters)

        val draft = prepared(letters)
        val (draftAlias, draftKey) = fontOf(draft.theme.documentStyles!!)
        val fromDraft = withMediator { fontFamilyResolver(letters, CatalogReleaseRef(letters, DraftRef.Next), draft.dependencies).resolve(draftAlias, draftKey, 400, false) }
        assertThat(fromDraft?.bytes).isEqualTo(brandFont)

        release(letters, "1.0.0")
        val released = released(letters, "1.0.0")
        val (alias, key) = fontOf(released.resolvedTheme.documentStyles!!)
        assertThat(released.fontFamilyResolver.resolve(alias, key, 400, false)?.bytes).isEqualTo(brandFont)
        assertThat(released.fontFamilyResolver.resolve(null, "corporate", 400, false)?.bytes).isEqualTo(lettersFont)
    }

    @Test
    fun `a base's own base is the one of the release it pins, also when the catalog itself pins another`() {
        val corp = catalog("inherit-diamond", "corp")
        val first = bytes("epistola/catalogs/system/binaries/fonts/inter/inter-Regular.ttf")
        val second = bytes("epistola/catalogs/system/binaries/fonts/inter/inter-Bold.ttf")
        withMediator {
            font(corp, "corporate", first)
            theme(corp, "base", mapOf("color" to "#111111", "fontFamily" to mapOf("key" to "corporate")))
        }
        release(corp, "1.0.0")
        val brand = catalogIn(corp.tenantKey, "brand")
        withMediator {
            declareDependency(corp.tenantKey, brand.key, on = corp.key, release = "1.0.0")
            theme(brand, "house", mapOf("fontSize" to "10pt"), base = CatalogThemeRef("base", "corp"))
        }
        release(brand, "1.0.0")
        withMediator {
            font(corp, "corporate", second)
            UpdateTheme(id(corp, "base"), documentStyles = mapOf("color" to "#222222", "fontFamily" to mapOf("key" to "corporate")), catalogVersion = null).execute()
        }
        release(corp, "2.0.0")
        val letters = catalogIn(corp.tenantKey, "letters")
        withMediator {
            declareDependency(corp.tenantKey, letters.key, on = brand.key, release = "1.0.0")
            declareDependency(corp.tenantKey, letters.key, on = corp.key, release = "2.0.0")
            theme(letters, "parks", base = CatalogThemeRef("house", "brand"))
        }
        template(letters, "parks", letters)

        val draft = prepared(letters)
        assertThat(draft.theme.documentStyles).containsEntry("color", "#111111")
        val (draftAlias, draftKey) = fontOf(draft.theme.documentStyles!!)
        val fromDraft = withMediator { fontFamilyResolver(letters, CatalogReleaseRef(letters, DraftRef.Next), draft.dependencies).resolve(draftAlias, draftKey, 400, false) }
        assertThat(fromDraft?.bytes).isEqualTo(first)
        val resolved = withMediator { GetResolvedTheme(id(letters, "parks"), catalogVersion = null).query() }!!
        assertThat(resolved.chain.map { it.key.value to it.version }).containsExactly("parks" to null, "house" to "1.0.0", "base" to "1.0.0")

        release(letters, "1.0.0")
        val released = released(letters, "1.0.0")
        assertThat(released.resolvedTheme.documentStyles).containsEntry("color", "#111111").containsEntry("fontSize", "10pt")
        val (alias, key) = fontOf(released.resolvedTheme.documentStyles!!)
        assertThat(released.fontFamilyResolver.resolve(alias, key, 400, false)?.bytes).isEqualTo(first)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `a theme of another catalog's draft reads the release that draft pins, as the later release does`(pinsAnother: Boolean) {
        val corp = catalog("inherit-draft", "corp")
        val first = bytes("epistola/catalogs/system/binaries/fonts/inter/inter-Regular.ttf")
        val second = bytes("epistola/catalogs/system/binaries/fonts/inter/inter-Bold.ttf")
        withMediator {
            font(corp, "corporate", first)
            theme(corp, "base", mapOf("color" to "#111111"))
        }
        release(corp, "1.0.0")
        val brand = catalogIn(corp.tenantKey, "brand")
        withMediator {
            declareDependency(corp.tenantKey, brand.key, on = corp.key, release = "1.0.0")
            // The base is read from corp by the theme, the font by what the theme itself sets.
            theme(brand, "house", mapOf("fontFamily" to mapOf("key" to "corporate", "catalogKey" to "corp")), base = CatalogThemeRef("base", "corp"))
            font(corp, "corporate", second)
            UpdateTheme(id(corp, "base"), documentStyles = mapOf("color" to "#222222"), catalogVersion = null).execute()
        }
        val letters = catalogIn(corp.tenantKey, "letters")
        if (pinsAnother) {
            release(corp, "2.0.0")
            withMediator { declareDependency(corp.tenantKey, letters.key, on = corp.key, release = "2.0.0") }
        }
        withMediator {
            // Brand has no release, so this names its draft; releasing it turns that into a pin.
            assertThat(declareDependency(corp.tenantKey, letters.key, on = brand.key).single { it.catalogKey == "brand" }.namesDraft).isTrue
            theme(letters, "parks", base = CatalogThemeRef("house", "brand"))
        }
        template(letters, "parks", letters)

        fun preview(): Pair<Any?, ByteArray?> {
            val draft = prepared(letters)
            val (alias, key) = fontOf(draft.theme.documentStyles!!)
            return draft.theme.documentStyles!!["color"] to withMediator { fontFamilyResolver(letters, CatalogReleaseRef(letters, DraftRef.Next), draft.dependencies).resolve(alias, key, 400, false) }?.bytes
        }
        val (color, font) = preview()
        val chain = withMediator { GetResolvedTheme(id(letters, "parks"), catalogVersion = null).query() }!!.chain.map { it.key.value to it.version }

        release(brand, "1.0.0")
        release(letters, "1.0.0")
        val released = released(letters, "1.0.0")
        val (alias, key) = fontOf(released.resolvedTheme.documentStyles!!)
        assertThat(released.resolvedTheme.documentStyles).containsEntry("color", "#111111")
        assertThat(released.fontFamilyResolver.resolve(alias, key, 400, false)?.bytes).isEqualTo(first)

        SoftAssertions.assertSoftly { softly ->
            softly.assertThat(color).`as`("the base's color in the preview").isEqualTo(released.resolvedTheme.documentStyles!!["color"])
            softly.assertThat(font.contentEquals(first)).`as`("the preview draws in the font of the pinned release").isTrue
            softly.assertThat(chain).containsExactly("parks" to null, "house" to null, "base" to "1.0.0")
        }
    }

    @Test
    fun `a theme of another catalog's draft reads the draft that one names, though this catalog pins a release`() {
        val corp = catalog("inherit-draft-of-draft", "corp")
        val released = bytes("epistola/catalogs/system/binaries/fonts/inter/inter-Regular.ttf")
        val drafted = bytes("epistola/catalogs/system/binaries/fonts/inter/inter-Bold.ttf")
        withMediator {
            font(corp, "corporate", released)
            theme(corp, "base", mapOf("color" to "#111111", "fontFamily" to mapOf("key" to "corporate")))
        }
        release(corp, "1.0.0")
        val brand = catalogIn(corp.tenantKey, "brand")
        val letters = catalogIn(corp.tenantKey, "letters")
        withMediator {
            font(corp, "corporate", drafted)
            UpdateTheme(id(corp, "base"), documentStyles = mapOf("color" to "#222222", "fontFamily" to mapOf("key" to "corporate")), catalogVersion = null).execute()
            declareDependency(corp.tenantKey, brand.key, on = corp.key, draft = true)
            theme(brand, "house", base = CatalogThemeRef("base", "corp"))
            declareDependency(corp.tenantKey, letters.key, on = corp.key, release = "1.0.0")
            declareDependency(corp.tenantKey, letters.key, on = brand.key)
            theme(letters, "parks", base = CatalogThemeRef("house", "brand"))
        }
        template(letters, "parks", letters)

        val draft = prepared(letters)
        val (alias, key) = fontOf(draft.theme.documentStyles!!)
        val font = withMediator { fontFamilyResolver(letters, CatalogReleaseRef(letters, DraftRef.Next), draft.dependencies).resolve(alias, key, 400, false) }?.bytes
        assertThat(draft.theme.documentStyles).containsEntry("color", "#222222")
        assertThat(font.contentEquals(drafted)).`as`("the preview draws in the font of the draft").isTrue
        val chain = withMediator { GetResolvedTheme(id(letters, "parks"), catalogVersion = null).query() }!!.chain
        assertThat(chain.map { it.key.value to it.version }).containsExactly("parks" to null, "house" to null, "base" to null)
    }

    /** The overlap is made real: the first save is held open while the second starts. */
    @Test
    fun `two saves at once cannot together make a cycle`() {
        val letters = catalog("inherit-race", "letters")
        withMediator {
            theme(letters, "house")
            theme(letters, "parks")
        }
        val saved = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val threads = Executors.newFixedThreadPool(2)
        try {
            val holder = threads.submit {
                withMediator {
                    TransactionTemplate(transactionManager).executeWithoutResult {
                        UpdateTheme(id(letters, "house"), inheritsFrom = listOf(CatalogThemeRef("parks")), catalogVersion = null).execute()
                        saved.countDown()
                        finish.await(10, TimeUnit.SECONDS)
                    }
                }
            }
            assertThat(saved.await(10, TimeUnit.SECONDS)).isTrue()
            val contender = threads.submit {
                withMediator { UpdateTheme(id(letters, "parks"), inheritsFrom = listOf(CatalogThemeRef("house")), catalogVersion = null).execute() }
            }
            assertThatThrownBy { contender.get(1, TimeUnit.SECONDS) }.`as`("the second save waits for the first").isInstanceOf(TimeoutException::class.java)
            finish.countDown()
            holder.get(10, TimeUnit.SECONDS)
            assertThatThrownBy { contender.get(10, TimeUnit.SECONDS) }.cause()
                .isInstanceOfSatisfying(ValidationException::class.java) { assertThat(it.code).isEqualTo(ValidationCode.THEME_BASE_CYCLE) }
        } finally {
            finish.countDown()
            threads.shutdownNow()
        }
    }

    @Test
    fun `a base without a key is refused`() {
        val letters = catalog("inherit-blank", "letters")
        withMediator {
            theme(letters, "house")
            for (key in listOf("", " ")) {
                assertThatThrownBy { theme(letters, "parks", base = CatalogThemeRef(key)) }.isInstanceOf(ValidationException::class.java)
                assertThatThrownBy { UpdateTheme(id(letters, "house"), inheritsFrom = listOf(CatalogThemeRef(key)), catalogVersion = null).execute() }.isInstanceOf(ValidationException::class.java)
            }
        }
    }

    @Test
    fun `a base that comes back to the theme is refused`() {
        val letters = catalog("inherit-cycle", "letters")
        withMediator {
            theme(letters, "house")
            theme(letters, "parks", base = CatalogThemeRef("house"))
            refused(ValidationCode.THEME_BASE_CYCLE) { UpdateTheme(id(letters, "house"), inheritsFrom = listOf(CatalogThemeRef("parks")), catalogVersion = null).execute() }
            refused(ValidationCode.THEME_BASE_CYCLE) { UpdateTheme(id(letters, "house"), inheritsFrom = listOf(CatalogThemeRef("house")), catalogVersion = null).execute() }
        }
        assertThat(withMediator { GetTheme(id(letters, "house"), catalogVersion = null).query() }!!.inheritsFrom).isEmpty()
    }

    @Test
    fun `an eleventh theme is refused, also when it is put under the others`() {
        val letters = catalog("inherit-deep", "letters")
        withMediator {
            theme(letters, "theme-1")
            (2..10).forEach { theme(letters, "theme-$it", base = CatalogThemeRef("theme-${it - 1}")) }
            refused(ValidationCode.THEME_BASES_TOO_MANY) { theme(letters, "theme-11", base = CatalogThemeRef("theme-10")) }
            theme(letters, "ground")
            refused(ValidationCode.THEME_BASES_TOO_MANY) { UpdateTheme(id(letters, "theme-1"), inheritsFrom = listOf(CatalogThemeRef("ground")), catalogVersion = null).execute() }
        }
    }

    @Test
    fun `a base named twice is refused, also when once by the catalog's own key`() {
        val letters = catalog("inherit-twice", "letters")
        withMediator {
            theme(letters, "house")
            theme(letters, "parks")
            for (twice in listOf(listOf(CatalogThemeRef("house"), CatalogThemeRef("house")), listOf(CatalogThemeRef("house"), CatalogThemeRef("house", "letters")))) {
                assertThatThrownBy { UpdateTheme(id(letters, "parks"), inheritsFrom = twice, catalogVersion = null).execute() }
                    .isInstanceOf(ValidationException::class.java).hasMessageContaining("'house' more than once")
                assertThatThrownBy { CreateTheme(id(letters, "forms"), "Forms", inheritsFrom = twice, catalogVersion = null).execute() }
                    .isInstanceOf(ValidationException::class.java).hasMessageContaining("'house' more than once")
            }
        }
    }

    @Test
    fun `more bases than a theme can have are refused before any is looked up`() {
        val letters = catalog("inherit-many", "letters")
        withMediator {
            refused(ValidationCode.THEME_BASES_TOO_MANY) { theme(letters, "parks", bases = (1..10).map { CatalogThemeRef("nowhere-$it") }) }
        }
    }

    @Test
    fun `a base that is not there, or of a catalog not declared, is refused`() {
        val brand = catalog("inherit-missing", "brand")
        withMediator { theme(brand, "house") }
        release(brand, "1.0.0")
        val letters = catalogIn(brand.tenantKey, "letters")
        withMediator {
            refused(ValidationCode.CATALOG_REFERENCE_UNRESOLVED) { theme(letters, "parks", base = CatalogThemeRef("nowhere")) }
            refused(ValidationCode.DEPENDENCY_CATALOG_UNDECLARED) { theme(letters, "parks", base = CatalogThemeRef("house", "brand")) }
        }
    }

    @Test
    fun `a cycle that arrived by import is refused on release`() {
        val letters = catalog("inherit-import", "letters")
        withMediator {
            theme(letters, "house")
            theme(letters, "parks", base = CatalogThemeRef("house"))
            ImportTheme(letters, catalogVersion = null, slug = "house", name = "House", inheritsFrom = listOf(CatalogThemeRef("parks"))).execute()
            assertThatThrownBy { release(letters, "1.0.0") }.hasMessageContaining("inherits from itself")
            assertThatThrownBy { GetResolvedTheme(id(letters, "parks"), catalogVersion = null).query() }.isInstanceOf(ThemeBasesUnresolvedException::class.java)
        }
    }

    @Test
    fun `a theme another inherits from cannot be deleted until that one lets go of it`() {
        val letters = catalog("inherit-delete", "letters")
        withMediator {
            theme(letters, "house")
            theme(letters, "parks", base = CatalogThemeRef("house"))
            assertThatThrownBy { DeleteTheme(id(letters, "house"), catalogVersion = null).execute() }
                .isInstanceOf(ThemeInUseException::class.java).hasMessageContaining("theme parks")
            assertThat(UpdateTheme(id(letters, "parks"), inheritsFrom = emptyList(), catalogVersion = null).execute()!!.inheritsFrom).isEmpty()
            assertThat(DeleteTheme(id(letters, "house"), catalogVersion = null).execute()).isTrue()
        }
    }

    @Test
    fun `a theme's usage includes what uses a theme that inherits from it`() {
        val brand = catalog("inherit-usage", "brand")
        withMediator {
            theme(brand, "house")
            theme(brand, "other")
        }
        release(brand, "1.0.0")
        val letters = catalogIn(brand.tenantKey, "letters")
        withMediator {
            declareDependency(brand.tenantKey, letters.key, on = brand.key)
            theme(letters, "parks", base = CatalogThemeRef("house", "brand"))
            theme(letters, "playgrounds", base = CatalogThemeRef("parks"))
            // Named as the base is, but another theme.
            theme(letters, "house")
        }
        template(letters, "playgrounds", letters)

        withMediator {
            fun through(catalog: CatalogId, key: String) = GetThemeUsagePage(id(catalog, key), catalogVersion = null).query().also { assertThat(it.total).isEqualTo(it.items.size) }.items.map { it.throughTheme }
            assertThat(through(letters, "playgrounds")).containsExactly(null)
            assertThat(through(letters, "parks")).containsExactly("playgrounds")
            assertThat(through(brand, "house")).containsExactly("playgrounds")
            assertThat(through(letters, "house")).isEmpty()
            assertThat(through(brand, "other")).isEmpty()

            fun heirs(catalog: CatalogId, key: String) = GetThemeUsagePage(id(catalog, key), catalogVersion = null).query().inheritedBy.map { it.name }
            assertThat(heirs(brand, "house")).containsExactly("parks", "playgrounds")
            assertThat(heirs(letters, "parks")).containsExactly("playgrounds")
            assertThat(heirs(letters, "playgrounds")).isEmpty()
            assertThat(heirs(letters, "house")).isEmpty()

            // Also while no template uses the theme that inherits.
            theme(letters, "forms")
            theme(letters, "counters", base = CatalogThemeRef("forms"))
            assertThat(through(letters, "forms")).isEmpty()
            assertThat(heirs(letters, "forms")).containsExactly("counters")
        }
    }

    private fun refused(code: ValidationCode, block: () -> Unit) {
        assertThatThrownBy { block() }.isInstanceOfSatisfying(ValidationException::class.java) { assertThat(it.code).isEqualTo(code) }
    }

    private fun fontOf(styles: Map<String, Any>): Pair<String?, String> = (styles.getValue("fontFamily") as Map<*, *>).let { it["catalogKey"] as String? to it["key"] as String }

    private fun theme(catalog: CatalogId, key: String, styles: Map<String, Any> = emptyMap(), base: CatalogThemeRef? = null, presets: BlockStylePresets? = null, bases: List<CatalogThemeRef> = listOfNotNull(base)) {
        CreateTheme(id(catalog, key), key, documentStyles = styles, blockStylePresets = presets, inheritsFrom = bases, catalogVersion = null).execute()
    }

    private fun id(catalog: CatalogId, key: String) = ThemeId(ThemeKey.of(key), catalog)

    private fun font(catalog: CatalogId, key: String, bytes: ByteArray) {
        ImportFont(catalog = catalog, slug = key, name = key, kind = FontKind.SANS.wire, variants = listOf(ImportFontVariant(400, false, "font/ttf", bytes)), catalogVersion = null).execute()
    }

    private fun bytes(path: String): ByteArray = requireNotNull(javaClass.classLoader.getResourceAsStream(path)) { path }.use { it.readBytes() }

    private val invoice = TemplateKey.of("invoice")

    private fun template(catalog: CatalogId, theme: String, themeCatalog: CatalogId) = withMediator {
        val template = TemplateId(invoice, catalog)
        CreateDocumentTemplate(template, "Invoice", catalogVersion = null).execute().withRequiredDataExample()
        UpdateDocumentTemplate(template, themeId = ThemeKey.of(theme), themeCatalog = themeCatalog, catalogVersion = null).execute()
        MarkVariantReady(VariantId(VariantKey.INITIAL, template), catalogVersion = null).execute()
    }

    private fun prepared(catalog: CatalogId) = withMediator {
        PrepareDraftRender(catalog, invoice, VariantKey.INITIAL, JsonNodeFactory.instance.objectNode().put("name", "x"), CatalogReleaseRef(catalog, DraftRef.Next)).query()
    }

    private fun released(catalog: CatalogId, version: String) = withMediator { source.resolve(GetTenant(catalog.tenantKey).query()!!, ReleaseRef(catalog, version), invoice.value, VariantKey.INITIAL.value) }

    private fun release(catalog: CatalogId, version: String) = withMediator {
        MarkCatalogReady(catalog, catalogVersion = null).execute()
        ReleaseCatalogDraft(catalog = catalog, version = version, catalogVersion = null).execute()
    }

    private fun catalog(tenant: String, key: String): CatalogId = catalogIn(createTenant(tenant).id, key)

    private fun catalogIn(tenant: TenantKey, key: String): CatalogId {
        withMediator { CreateCatalog(tenantKey = tenant, id = CatalogKey.of(key), name = key).execute() }
        return testCatalog(TenantId(tenant), CatalogKey.of(key))
    }
}
