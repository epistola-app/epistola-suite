// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The Exchange settings and the authorities and namespaces pages in Dutch (ADR 0057). */
class ExchangeDutchSmokeTest : DutchSmokeSupport() {

    @Test
    fun `the Exchange settings page is Dutch`() {
        val tenant = createTenant("Exchange NL").id
        val cookie = dutchSession()

        val page = dutchPage("/tenants/$tenant/exchange", cookie)
        assertThat(page).doesNotContain("Tenant connection", "Publication activity", "Default namespace")
        assertNoKeysOrMarkers(page)
    }

    @Test
    fun `the authorities and namespaces page and its dialog are Dutch`() {
        val tenant = createTenant("Authorities NL").id
        val cookie = dutchSession()

        val page = dutchPage("/tenants/$tenant/authorities", cookie)
        assertThat(page).contains("Autoriteiten en naamruimten", "Naamruimten van Epistola Exchange")
            .doesNotContain("Authorities &amp; namespaces", "Epistola Exchange namespaces", "Add a namespace")
        assertNoKeysOrMarkers(page)

        val grant = page("/tenants/$tenant/authorities/new", mapOf("Cookie" to cookie, "HX-Request" to "true"))
        assertThat(grant).contains("Domein", "Toevoegen").doesNotContain(">Domain<", ">Add<")
        assertNoKeysOrMarkers(grant)
    }
}
