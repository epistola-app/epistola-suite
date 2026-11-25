// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A code list's stored credential follows its source only within one origin ([sameOrigin]). */
class SameOriginTest {

    @Test
    fun `another path or query on the same origin is the same origin`() {
        assertThat(sameOrigin("https://lists.example/a.json", "https://lists.example/v2/b.json?x=1")).isTrue()
        assertThat(sameOrigin("https://Lists.Example/a.json", "HTTPS://lists.example/a.json")).isTrue()
        assertThat(sameOrigin("https://lists.example:443/a.json", "https://lists.example/a.json")).isTrue()
    }

    @Test
    fun `another host, port or scheme is another origin`() {
        assertThat(sameOrigin("https://lists.example/a.json", "https://attacker.example/a.json")).isFalse()
        assertThat(sameOrigin("https://lists.example/a.json", "https://lists.example.attacker.example/a.json")).isFalse()
        assertThat(sameOrigin("https://lists.example/a.json", "https://lists.example:8443/a.json")).isFalse()
        assertThat(sameOrigin("https://lists.example/a.json", "http://lists.example/a.json")).isFalse()
        assertThat(sameOrigin("https://lists.example/a.json", "https://user@attacker.example/a.json")).isFalse()
    }

    @Test
    fun `a missing or malformed URL matches only itself`() {
        assertThat(sameOrigin(null, null)).isTrue()
        assertThat(sameOrigin("https://lists.example/a.json", null)).isFalse()
        assertThat(sameOrigin("https://lists.example/a b.json", "https://lists.example/a.json")).isFalse()
        assertThat(sameOrigin("not a url", "not a url")).isTrue()
    }
}
