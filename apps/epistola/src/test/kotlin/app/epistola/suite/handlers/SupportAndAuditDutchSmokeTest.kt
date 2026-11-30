// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The support, version-check and audit pages in Dutch (ADR 0057): no English left behind, no message key shown. */
class SupportAndAuditDutchSmokeTest : DutchSmokeSupport() {

    @Test
    fun `the tenant's support pages are Dutch`() {
        val tenant = createTenant("Support NL").id
        val cookie = dutchSession()

        val overview = dutchPage("/tenants/$tenant/support", cookie)
        assertThat(overview).contains("Verbinding").doesNotContain("This installation", "Support settings")
        assertNoKeysOrMarkers(overview)

        val mirror = dutchPage("/tenants/$tenant/support/mirror", cookie)
        assertThat(mirror).contains("Catalogmirror").doesNotContain("Catalog mirror", "Last sync")
        assertNoKeysOrMarkers(mirror)

        val requests = dutchPage("/tenants/$tenant/support/requests", cookie)
        assertThat(requests).doesNotContain("New support request")
        assertNoKeysOrMarkers(requests)

        val audit = dutchPage("/tenants/$tenant/audit", cookie)
        assertThat(audit).contains("Wie wat wanneer deed").doesNotContain("Who did what")
        assertNoKeysOrMarkers(audit)
    }

    @Test
    fun `the platform's support, support request and sharing pages are Dutch`() {
        val cookie = dutchSession()

        val connections = dutchPage("/platform/support", cookie)
        assertThat(connections).contains("Ondersteuningsverbindingen").doesNotContain("Support connections</h", "Add connection")
        assertNoKeysOrMarkers(connections)

        val desk = dutchPage("/platform/support-requests", cookie)
        assertThat(desk).contains("Supportverzoeken").doesNotContain("All statuses", "Clear filters")
        assertNoKeysOrMarkers(desk)

        val sharing = dutchPage("/platform/sharing", cookie)
        assertThat(sharing).contains("Gedeeld met Epistola").doesNotContain("Installation check", "Product discovery")
        assertNoKeysOrMarkers(sharing)
    }
}
