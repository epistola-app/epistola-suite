// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import app.epistola.suite.assets.AssetMediaType
import app.epistola.suite.assets.commands.UploadAsset
import app.epistola.suite.common.ids.AssetKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The pages of a catalog's resources in Dutch (ADR 0057): their lists and create dialogs. */
class ResourcePagesDutchSmokeTest : DutchSmokeSupport() {

    private fun inCatalog(area: String): Triple<String, String, String> {
        val tenant = createTenant("Resources NL")
        return Triple(tenant.id.value, "default", area)
    }

    private fun list(area: String): Pair<String, String> {
        val (tenant, catalog) = inCatalog(area).let { it.first to it.second }
        val cookie = dutchSession()
        return dutchPage("/tenants/$tenant/catalogs/$catalog/$area", cookie) to page("/tenants/$tenant/catalogs/$catalog/$area/new", mapOf("Cookie" to cookie, "HX-Request" to "true"))
    }

    @Test
    fun `the stencils list and dialog are Dutch`() {
        val (list, dialog) = list("stencils")

        assertThat(list).contains("Nieuwe stencil", "Nog geen stencils").doesNotContain("New stencil", "No stencils yet")
        assertNoKeysOrMarkers(list)
        assertThat(dialog).contains("Stencil-ID", "Stencil aanmaken", "Annuleren").doesNotContain("Create stencil")
        assertNoKeysOrMarkers(dialog)
    }

    @Test
    fun `the themes list and dialog are Dutch`() {
        val (list, dialog) = list("themes")

        assertThat(list).contains("Nieuw thema", "Nog geen thema&#39;s").doesNotContain("New theme", "No themes yet")
        assertNoKeysOrMarkers(list)
        assertThat(dialog).contains("Thema-ID", "Thema aanmaken", "Annuleren").doesNotContain("Create theme")
        assertNoKeysOrMarkers(dialog)
    }

    @Test
    fun `the code lists list and dialog are Dutch`() {
        val (list, dialog) = list("code-lists")

        assertThat(list).contains("Nieuwe codelijst", "Nog geen codelijsten").doesNotContain("New code list", "No code lists yet")
        assertNoKeysOrMarkers(list)
        assertThat(dialog).contains("Weergavenaam", "Codelijst aanmaken", "Item toevoegen", "Annuleren").doesNotContain("Create code list", "Add entry")
        assertNoKeysOrMarkers(dialog)
    }

    @Test
    fun `the attributes list and dialog are Dutch`() {
        val (list, dialog) = list("attributes")

        assertThat(list).contains("Nieuw kenmerk", "Nog geen kenmerken").doesNotContain("New attribute", "No attributes yet")
        assertNoKeysOrMarkers(list)
        assertThat(dialog).contains("Kenmerk-ID", "Kenmerk aanmaken", "Waardebeperking", "Annuleren").doesNotContain("Create attribute", "Value constraint")
        assertNoKeysOrMarkers(dialog)
    }

    @Test
    fun `the fonts list and dialog are Dutch`() {
        val (list, dialog) = list("fonts")

        assertThat(list).contains("Lettertype uploaden", "Nog geen lettertypen").doesNotContain("Upload font", "No fonts yet")
        assertNoKeysOrMarkers(list)
        assertThat(dialog).contains("Weergavenaam", "Stijl toevoegen", "Uploaden", "Annuleren").doesNotContain("Add face")
        assertNoKeysOrMarkers(dialog)
    }

    @Test
    fun `the images list and dialog are Dutch`() {
        val (list, dialog) = list("images")

        assertThat(list).contains("Afbeelding uploaden", "Nog geen afbeeldingen").doesNotContain("Upload image", "No images yet")
        assertNoKeysOrMarkers(list)
        assertThat(dialog).contains("Afbeeldingsbestand", "Sleep een afbeelding hierheen of", "Uploaden").doesNotContain("Image file")
        assertNoKeysOrMarkers(dialog)
    }

    @Test
    fun `an image's size is written with the decimal comma in Dutch`() {
        val tenant = createTenant("Image size NL")
        // 1536 bytes: 1.5 KB, the one number on the images list.
        val prefix = """<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"><title>"""
        val suffix = "</title></svg>"
        val svg = (prefix + "x".repeat(1536 - prefix.length - suffix.length) + suffix).toByteArray()
        withMediator {
            UploadAsset(testCatalog(tenant.id, "default"), "Logo", AssetMediaType.SVG, svg, null, null, AssetKey.of("logo"), catalogVersion = null).execute()
        }

        assertThat(dutchPage("/tenants/${tenant.id.value}/catalogs/default/images", dutchSession())).contains("1,5 KB").doesNotContain("1.5 KB")
        assertThat(englishPage("/tenants/${tenant.id.value}/catalogs/default/images")).contains("1.5 KB")
    }
}
