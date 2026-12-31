// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A text of a catalog the template's catalog declares names its data type as its own catalog does;
 * the contract editor gets it as the template's catalog reaches it, through the declaration's alias.
 */
class ContractTextDataTypeTest {
    @Test
    fun `that catalog's own data type is reached through the alias`() {
        assertThat(throughAlias("epistola:dataType/case", "shared")).isEqualTo("epistola:dataType/shared/case")
    }

    @Test
    fun `a data type of a catalog it declares in turn is out of reach, and is given as written`() {
        assertThat(throughAlias("epistola:dataType/base/case", "shared")).isEqualTo("epistola:dataType/base/case")
        assertThat(throughAlias("not-a-reference", "shared")).isEqualTo("not-a-reference")
    }
}
