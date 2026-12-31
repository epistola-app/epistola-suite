// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.themes

import app.epistola.catalog.protocol.CatalogThemeRef
import app.epistola.catalog.theme.ThemeBases
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** What a theme may name to inherit from, before any of it is looked up (contract ADR 0007). */
class ThemeBasesValidationTest {
    private val parks = ThemeId(ThemeKey.of("parks"), CatalogId("local", CatalogKey.of("letters"), TenantId(TenantKey.of("acme"))))

    private fun refused(vararg bases: CatalogThemeRef) = assertThrows<ValidationException> { validateBases(parks, bases.toList()) }.also { assertThat(it.field).isEqualTo("inheritsFrom") }

    @Test
    fun `themes of the same key in different catalogs are different themes`() {
        validateBases(parks, listOf(CatalogThemeRef("house"), CatalogThemeRef("house", "brand"), CatalogThemeRef("house", "shared")))
        validateBases(parks, emptyList())
    }

    @Test
    fun `one theme named twice is refused, with or without its catalog`() {
        refused(CatalogThemeRef("house"), CatalogThemeRef("house"))
        refused(CatalogThemeRef("house", "letters"), CatalogThemeRef("other"), CatalogThemeRef("house"))
        refused(CatalogThemeRef("house", "brand"), CatalogThemeRef("house", "brand"))
    }

    @Test
    fun `a base without a usable key is refused`() {
        assertThat(refused(CatalogThemeRef("Not A Key")).message).contains("needs its key")
    }

    @Test
    fun `the theme itself counts towards the most themes there can be`() {
        val most = (1 until ThemeBases.MAX_THEMES).map { CatalogThemeRef("base-$it") }

        validateBases(parks, most)
        assertThat(refused(*most.toTypedArray(), CatalogThemeRef("one-more")).code).isEqualTo(ValidationCode.THEME_BASES_TOO_MANY)
    }
}
