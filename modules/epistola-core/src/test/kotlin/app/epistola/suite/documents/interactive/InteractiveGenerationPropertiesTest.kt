// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.interactive

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.util.unit.DataSize

/** The size of what a form sends back is bounded, and the bound itself too: it is read into memory. */
class InteractiveGenerationPropertiesTest {
    @Test
    fun `the most data a form takes back is 1 MB, and can be set from 64 KB to 16 MB`() {
        assertThat(InteractiveGenerationProperties().maxDataSize).isEqualTo(DataSize.ofMegabytes(1))

        for (size in listOf(DataSize.ofKilobytes(64), DataSize.ofMegabytes(16))) {
            assertThat(InteractiveGenerationProperties(maxDataSize = size).maxDataSize).isEqualTo(size)
        }
        for (size in listOf(DataSize.ofBytes(64 * 1024 - 1), DataSize.ofBytes(16 * 1024 * 1024 + 1), DataSize.ofBytes(-1))) {
            assertThatThrownBy { InteractiveGenerationProperties(maxDataSize = size) }
                .`as`("$size").isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("max-data-size")
        }
    }
}
