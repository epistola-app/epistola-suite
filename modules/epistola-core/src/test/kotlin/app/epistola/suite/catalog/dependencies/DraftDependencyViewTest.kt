// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.dependencies

import app.epistola.suite.catalog.dependencies.DraftDependencyView.Named
import app.epistola.suite.catalog.dependencies.DraftDependencyView.Source
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

/** Which version of a catalog a reference names, by where that reference is written (ADR 0026). */
class DraftDependencyViewTest {
    private val letters = catalog("letters")
    private val brand = catalog("brand")
    private val shared = catalog("shared")
    private val fonts = catalog("fonts")

    private val brandDraft = Source.Draft(brand, UUID.randomUUID(), "next")
    private val sharedDraft = Source.Draft(shared, UUID.randomUUID(), "a:b")

    private fun catalog(key: String) = CatalogId("local", CatalogKey.of(key), TenantId(TenantKey.of("acme")))

    private fun release(catalog: CatalogId, version: String) = Source.Release(catalog, version)

    /** What letters' draft reads: [sources], where each of them declares [pins] by the key of the catalog. */
    private fun view(vararg sources: Source, pins: Map<Source, List<Source>> = emptyMap()) = DraftDependencyView(
        ownCatalog = letters,
        sources = sources.associateBy { it.catalog },
        aliases = mapOf(letters to sources.associate { it.catalog.key.value to it.catalog }),
        assembler = null,
        live = { _, alias -> fonts.takeIf { alias == "fonts" } },
        pins = { source -> pins[source].orEmpty().associateBy { it.catalog.key.value } },
    )

    @Test
    fun `the draft's own content names itself, what it declares, or a catalog read live`() {
        val view = view(release(brand, "1.0.0"))

        assertThat(view.named(letters, null, null)).isEqualTo(Named(letters, source = null, version = null))
        assertThat(view.named(letters, null, "letters")).isEqualTo(Named(letters, source = null, version = null))
        assertThat(view.named(letters, null, "brand")).isEqualTo(Named(brand, release(brand, "1.0.0"), "1.0.0"))
        assertThat(view.named(letters, null, "fonts")).isEqualTo(Named(fonts, source = null, version = null))
        assertThat(view.named(letters, null, "nowhere")).isNull()
    }

    @Test
    fun `content of a release names that release, and the ones it pins, whatever the draft reads`() {
        val view = view(release(brand, "2.0.0"), release(shared, "2.0.0"), pins = mapOf(release(brand, "1.0.0") to listOf(release(shared, "1.0.0"))))

        assertThat(view.named(brand, "1.0.0", null)).isEqualTo(Named(brand, release(brand, "1.0.0"), "1.0.0"))
        assertThat(view.named(brand, "1.0.0", "shared")).isEqualTo(Named(shared, release(shared, "1.0.0"), "1.0.0"))
        assertThat(view.named(letters, null, "shared")).isEqualTo(Named(shared, release(shared, "2.0.0"), "2.0.0"))
    }

    @Test
    fun `content of a named draft names that draft, and what it declares, whatever this draft reads`() {
        val view = view(brandDraft, release(shared, "2.0.0"), pins = mapOf(brandDraft to listOf(release(shared, "1.0.0"))))

        assertThat(view.named(letters, null, "brand")).isEqualTo(Named(brand, brandDraft, version = null))
        assertThat(view.named(brand, null, null)).isEqualTo(Named(brand, brandDraft, version = null))
        assertThat(view.named(brand, null, "shared")).isEqualTo(Named(shared, release(shared, "1.0.0"), "1.0.0"))
    }

    @Test
    fun `a draft that only another draft names is told apart by its version, which leads back to it`() {
        val view = view(brandDraft, release(shared, "2.0.0"), pins = mapOf(brandDraft to listOf(sharedDraft), sharedDraft to listOf(release(fonts, "3.0.0"))))

        val named = view.named(brand, null, "shared")!!
        assertThat(named.draft).isEqualTo(sharedDraft)
        assertThat(named.version).isNotNull()

        assertThat(view.named(shared, named.version, null)).isEqualTo(named)
        assertThat(view.named(shared, named.version, "fonts")).isEqualTo(Named(fonts, release(fonts, "3.0.0"), "3.0.0"))
    }
}
