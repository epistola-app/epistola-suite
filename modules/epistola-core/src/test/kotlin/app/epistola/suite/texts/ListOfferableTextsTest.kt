// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.suite.mediator.query
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.texts.queries.ListOfferableTexts
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The texts a field of a template can offer are those of its catalog and of each catalog that
 * catalog declares, each with the alias a source names that catalog by (ADR 0059, rule 2).
 */
class ListOfferableTextsTest : StandardTextsTestBase() {
    @Test
    fun `the template's catalog comes first, then each it declares by its alias, with their texts`() {
        val tenant = released("offerable-texts")

        val offerable = withMediator { ListOfferableTexts(testCatalog(tenant, letters), catalogVersion = null).query() }

        assertThat(offerable.catalogs.first().alias).isNull()
        assertThat(offerable.catalogs.first().catalog).isEqualTo(testCatalog(tenant, letters))
        assertThat(offerable.catalogs.map { it.alias }).contains("shared")
        assertThat(offerable.texts.filter { it.alias == "shared" }.map { it.text.key.value }).containsExactly("shared-note")
        assertThat(offerable.texts.filter { it.alias == null }.map { it.text.key.value })
            .containsExactlyInAnyOrder("upheld", "reasoned", "computed", "titled", "unbound", "english-only", "other", "plain")
    }
}
