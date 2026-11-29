// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The login page and the error pages in Dutch (ADR 0057). */
class ErrorsAndLoginDutchSmokeTest : DutchSmokeSupport() {

    @Test
    fun `the login page and its messages are Dutch`() {
        val cookie = dutchSession()
        val login = dutchPage("/login", cookie)
        assertThat(login).contains("""lang="nl"""", "Platform voor het maken van documenten", "Inloggen - Epistola Suite")
            .doesNotContain("Document Creation Platform", "Login - Epistola Suite")
        assertNoKeysOrMarkers(login)

        val failed = dutchPage("/login?error", cookie)
        assertThat(failed).contains("Ongeldige gebruikersnaam of wachtwoord").doesNotContain("Invalid username or password")
        assertNoKeysOrMarkers(failed)

        val loggedOut = dutchPage("/login?logout", cookie)
        assertThat(loggedOut).contains("Je bent succesvol uitgelogd").doesNotContain("You have been logged out")
        assertNoKeysOrMarkers(loggedOut)
    }

    @Test
    fun `the page not found page is Dutch`() {
        val tenant = createTenant("Not Found NL")
        val page = page(
            "/tenants/${tenant.id.value}/no-such-page",
            mapOf("Cookie" to dutchSession(), "Accept" to "text/html"),
            status = 404,
        )

        assertThat(page).contains("Pagina niet gevonden", "Naar de tenant-home", "Alle tenants bekijken")
            .doesNotContain("Page not found", "Go to tenant home")
        assertNoKeysOrMarkers(page)
    }
}
