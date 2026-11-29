// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.loadtest

import app.epistola.suite.DutchSmokeSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The load test pages in Dutch (ADR 0055). */
class LoadTestDutchSmokeTest : DutchSmokeSupport() {

    @Test
    fun `the load test list and form are Dutch`() {
        val tenant = createTenant("Load NL").id
        val cookie = dutchSession()

        val list = dutchPage("/tenants/$tenant/load-tests", cookie)
        assertThat(list).contains("Nog geen belastingtests", "Nieuwe belastingtest").doesNotContain("No load tests yet", "New load test")
        assertNoKeysOrMarkers(list)

        val form = dutchPage("/tenants/$tenant/load-tests/new", cookie)
        assertThat(form).contains("Belastingtest starten", "Parameters van de belastingtest").doesNotContain("Load test parameters", "Start load test")
        assertNoKeysOrMarkers(form)
    }
}
