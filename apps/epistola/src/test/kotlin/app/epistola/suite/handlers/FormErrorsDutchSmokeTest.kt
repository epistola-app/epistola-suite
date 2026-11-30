// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What a form says when it refuses a post, in Dutch (ADR 0057): a field's message names the field by its label. */
class FormErrorsDutchSmokeTest : DutchSmokeSupport() {

    @Test
    fun `a refused environment form names the missing field in Dutch`() {
        val tenant = createTenant("Errors NL").id
        val cookie = dutchSession()

        val response = send(
            "POST",
            "/tenants/$tenant/environments",
            mapOf("Cookie" to cookie, "HX-Request" to "true", "Content-Type" to "application/x-www-form-urlencoded"),
            "slug=&name=",
        )

        assertThat(response.statusCode()).isEqualTo(422)
        assertThat(response.body()).contains("is verplicht").doesNotContain("is required")
        assertNoKeysOrMarkers(response.body())
    }
}
