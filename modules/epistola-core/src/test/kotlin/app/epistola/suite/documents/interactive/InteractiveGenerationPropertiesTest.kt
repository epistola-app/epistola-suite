// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.interactive

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.util.unit.DataSize

/**
 * What the settings refuse: where a form may be in a frame (#1746), over https and on this computer only
 * when the installation says so; and how much a form sends back, as it is read into memory.
 */
class InteractiveGenerationPropertiesTest {
    private val production = InteractiveGenerationProperties(publicBaseUrl = "https://suite.example.org")
    private val development = InteractiveGenerationProperties(publicBaseUrl = "http://localhost:4000", allowHttpLocalhost = true)

    @Test
    fun `an https page may show a form, and nothing else unless the installation allows localhost`() {
        for (properties in listOf(production, development)) {
            assertThat(listOf("https://cases.example.org", "https://cases.example.org:8443")).allMatch(properties::mayShowForms)
            assertThat(NEVER).noneMatch(properties::mayShowForms)
        }
        assertThat(LOCAL).noneMatch(production::mayShowForms)
        assertThat(LOCAL).allMatch(development::mayShowForms)
    }

    @Test
    fun `forms of an installation reached over http may not be in a frame, but for localhost when allowed`() {
        assertThat(production.formsMayBeFramed).isTrue
        assertThat(development.formsMayBeFramed).isTrue
        assertThat(development.copy(allowHttpLocalhost = false).formsMayBeFramed).isFalse
        assertThat(development.copy(publicBaseUrl = "http://suite.example.org").formsMayBeFramed).isFalse
        assertThat(InteractiveGenerationProperties().formsMayBeFramed).isFalse
    }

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

    private companion object {
        val LOCAL = listOf("http://localhost", "http://localhost:8080", "http://127.0.0.1:8080")
        val NEVER = listOf(
            "http://cases.example.org",
            "http://localhost.evil.test",
            "http://127.0.0.1.evil.test",
            "http://127.0.0.10",
            "http://192.168.1.10:8080",
            "https://[2001:db8::1]",
            "https://cases.example.org/zaken",
            "https://*.example.org",
            "cases.example.org",
        )
    }
}
