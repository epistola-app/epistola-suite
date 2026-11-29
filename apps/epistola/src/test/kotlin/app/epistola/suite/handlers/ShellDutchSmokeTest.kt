// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.mediator.execute
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The shared chrome and the tenant home in Dutch (ADR 0057): the workspace bar the app builds in Kotlin, the way
 * back, the home page with its notices, the session dialogs and the changelog dialog.
 */
class ShellDutchSmokeTest : DutchSmokeSupport() {

    @Test
    fun `the tenant home is Dutch`() {
        val tenant = createTenant("Home NL")
        withMediator { CreateCatalog(tenant.id, CatalogKey.of("letters"), "Letters").execute() }
        val page = dutchPage("/tenants/${tenant.id.value}", dutchSession())

        assertThat(page).contains("""lang="nl"""", "Aan de slag", "Nieuw bij Epistola?", "Lees hoe het werkt", "Maak een template", "Waar aan gewerkt wordt", "Gepubliceerd", "Uitgerold", "Nog niet", "Nog nergens uitgerold")
            .doesNotContain("Getting started", "Working on", "Not yet", "Not deployed anywhere yet", "Read how it works")
        assertNoKeysOrMarkers(page)
    }

    @Test
    fun `the session dialogs and the footer are Dutch`() {
        val tenant = createTenant("Session NL")
        val page = dutchPage("/tenants/${tenant.id.value}/environments", dutchSession())

        assertThat(page).contains("Je sessie verloopt binnenkort", "Je bent uitgelogd", "Opnieuw inloggen", "Ik ben al ingelogd", "Wijzigingslog", "API-documentatie")
            .doesNotContain("Session expiring soon", "You've been logged out", "Log in again")
        assertNoKeysOrMarkers(page)
    }

    @Test
    fun `the changelog dialog chrome is Dutch`() {
        val dialog = page("/changelog", mapOf("Cookie" to dutchSession(), "HX-Request" to "true"))

        // With or without entries, the dialog's own words are Dutch.
        assertThat(dialog).containsAnyOf("Doelgroep", "Geen wijzigingen beschikbaar.")
            .doesNotContain("Filter by audience", "No changelog entries available.", "Audience")
        assertNoKeysOrMarkers(dialog)
    }

    @Test
    fun `the bar inside a catalog and the way back from it are Dutch`() {
        val tenant = createTenant("Bar NL")
        withMediator { CreateCatalog(tenant.id, CatalogKey.of("letters"), "Letters").execute() }
        val cookie = dutchSession()
        val inCatalog = dutchPage("/tenants/${tenant.id.value}/catalogs/letters/browse", cookie)

        // The bar and the catalog's side nav; the catalog page's own content is translated with the catalog pages.
        assertThat(inCatalog).contains("Volgende release", "Overzicht", "Gepubliceerde releases").doesNotContain("Published releases", "Where you are")
        assertNoKeysOrMarkers(inCatalog)

        // The way back is worded when it is shown, in the language of the page it is shown on.
        val outside = dutchPage("/tenants/${tenant.id.value}/environments", cookie)
        assertThat(outside).contains("Terug naar de Letters catalog").doesNotContain("Back to the Letters catalog")
        assertThat(englishPage("/tenants/${tenant.id.value}/environments")).doesNotContain("Terug naar")
    }
}
