// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import app.epistola.suite.applications.commands.CreateApplication
import app.epistola.suite.mediator.execute
import app.epistola.suite.security.TenantRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The application pages in Dutch (ADR 0057): the list, an application and its dialogs. */
class ApplicationsDutchSmokeTest : DutchSmokeSupport() {

    @Test
    fun `the applications pages and dialogs are Dutch`() {
        val tenant = createTenant("Apps NL").id
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).execute() }
        val cookie = dutchSession()
        val htmx = mapOf("Cookie" to cookie, "HX-Request" to "true")
        val base = "/tenants/$tenant/applications"

        val list = dutchPage(base, cookie)
        assertThat(list).contains("Tabel met applicaties", "Nieuwe applicatie").doesNotContain("Applications table", "New application")
        assertNoKeysOrMarkers(list)

        val detail = dutchPage("$base/${app.id}", cookie)
        assertThat(detail).contains("Nieuwe API-sleutel", "Terugkeeradressen van formulieren", "Inbedadressen van formulieren", "Applicatie verwijderen")
            .doesNotContain("New API key", "Form return addresses", "Form embedding addresses", "Delete application")
        assertNoKeysOrMarkers(detail)

        val create = page("$base/new", htmx)
        assertThat(create).contains("Applicatie aanmaken").doesNotContain(">Create application<")
        assertNoKeysOrMarkers(create)
        assertThat(create).contains("Lezer", "Beheerder").doesNotContain(">Viewer<", ">Administrator<")

        val edit = page("$base/${app.id}/edit", htmx)
        assertThat(edit).contains("Applicatie bewerken").doesNotContain("Edit application")
        assertNoKeysOrMarkers(edit)

        val key = page("$base/${app.id}/keys/new", htmx)
        assertThat(key).contains("API-sleutel aanmaken", "authenticeert als").doesNotContain("Create API key", "authenticates as")
        assertNoKeysOrMarkers(key)

        val urls = page("$base/${app.id}/return-urls", htmx)
        assertNoKeysOrMarkers(urls)

        val origins = page("$base/${app.id}/embed-origins", htmx)
        assertThat(origins).contains("zonder pad").doesNotContain("without a path")
        assertNoKeysOrMarkers(origins)
        val form = htmx + ("Content-Type" to "application/x-www-form-urlencoded")
        for ((typed, said) in mapOf("https://zaken.example.org/pad" to "https://zaken.example.org/pad is geen adres dat een formulier kan tonen", "https://a.example.org%0A".repeat(21) to "Maximaal 20 adressen")) {
            val refused = send("POST", "$base/${app.id}/embed-origins", form, "origins=$typed").body()
            assertThat(refused).contains(said).doesNotContain("is not an address", "At most")
        }
    }
}
