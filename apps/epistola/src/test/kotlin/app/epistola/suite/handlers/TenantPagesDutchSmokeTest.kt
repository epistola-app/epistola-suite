// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The tenants list, the tenant's settings pages, the profile and the platform banner in Dutch (ADR 0057). */
class TenantPagesDutchSmokeTest : DutchSmokeSupport() {

    @Test
    fun `the tenants list and the new tenant dialog are Dutch`() {
        val cookie = dutchSession()
        createTenant("Tenants NL")
        val list = dutchPage("/", cookie)
        assertThat(list).contains("Nieuwe tenant", "Gedeeld met Epistola", "Sitebanner", "Aangemaakt", "Verwijderen", "Tenants zoeken...")
            .doesNotContain("New tenant", "Shared with Epistola", ">Created<", "Search tenants")
        assertNoKeysOrMarkers(list)

        val dialog = page("/tenants/new", mapOf("Cookie" to cookie, "HX-Request" to "true"))
        assertThat(dialog).contains("Tenant-ID", "Tenant aanmaken", "Annuleren").doesNotContain("Create tenant")
        assertNoKeysOrMarkers(dialog)
    }

    @Test
    fun `defaults, features and profile are Dutch`() {
        val tenant = createTenant("Settings NL")
        val cookie = dutchSession()

        val defaults = dutchPage("/tenants/${tenant.id.value}/defaults", cookie)
        assertThat(defaults).contains("Standaardwaarden", "Standaardlocale", "Locale overschrijven", "Catalog releases standaard publiceren", "Standaard van de applicatie")
            .doesNotContain("Default locale", "Locale override")
        assertNoKeysOrMarkers(defaults)

        val features = dutchPage("/tenants/${tenant.id.value}/features", cookie)
        assertThat(features).contains("Functieschakelaars", "Kwaliteit", "Schakelt kwaliteitscontroles in", "Instellingen opslaan")
            .doesNotContain("Feature toggles", "Enables quality checks")
        assertNoKeysOrMarkers(features)

        val profile = dutchPage("/profile", cookie)
        assertThat(profile).contains("Profiel", "Identiteit", "Autorisatie", "Weergavenaam").doesNotContain("Display name")
        assertNoKeysOrMarkers(profile)
    }

    @Test
    fun `the site banner page is Dutch`() {
        val banner = dutchPage("/platform/banner", dutchSession())

        assertThat(banner).contains("Sitebanner", "Bericht", "Ernst", "Waarschuwing", "De banner tonen")
            .doesNotContain("Show the banner", ">Warning<")
        assertNoKeysOrMarkers(banner)
    }
}
