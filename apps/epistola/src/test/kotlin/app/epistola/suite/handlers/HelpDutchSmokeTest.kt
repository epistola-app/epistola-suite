// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The help page is one template per language (ADR 0057): Dutch for a Dutch interface, English otherwise. */
class HelpDutchSmokeTest : DutchSmokeSupport() {

    @Test
    fun `the help page is Dutch for a Dutch interface and English otherwise`() {
        val tenant = createTenant("Help NL").id

        val dutch = dutchPage("/tenants/$tenant/help", dutchSession())
        assertThat(dutch).contains("Epistola in het kort", "Woorden die je tegenkomt", "data-testid=\"help-page\"")
            .doesNotContain("Words you will meet", "Epistola in short")
        assertNoKeysOrMarkers(dutch)

        val english = englishPage("/tenants/$tenant/help")
        assertThat(english).contains("Epistola in short", "Words you will meet").doesNotContain("Woorden die je tegenkomt")
    }
}
