// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

@Tag("unit")
class SafeRedirectTargetTest {
    @Test
    fun `a relative redirect field is used`() {
        assertThat(safeRedirectTarget("/tenants/acme/environments?x=1", null, "localhost")).isEqualTo("/tenants/acme/environments?x=1")
    }

    @Test
    fun `anything that could leave the site is refused`() {
        listOf("//evil.example", "https://evil.example", "/\\evil.example", "javascript:alert(1)", "evil", "/a\r\nSet-Cookie: x=1", "").forEach {
            assertThat(safeRedirectTarget(it, null, "localhost")).`as`(it).isEqualTo("/")
        }
    }

    @Test
    fun `the Referer is used only for this host, as a path`() {
        assertThat(safeRedirectTarget(null, "http://localhost:4000/tenants/acme?tab=2", "localhost")).isEqualTo("/tenants/acme?tab=2")
        assertThat(safeRedirectTarget(null, "https://evil.example/tenants/acme", "localhost")).isEqualTo("/")
        assertThat(safeRedirectTarget(null, "not a uri", "localhost")).isEqualTo("/")
        assertThat(safeRedirectTarget(null, null, "localhost")).isEqualTo("/")
    }

    @Test
    fun `a bad redirect field falls back to a good Referer`() {
        assertThat(safeRedirectTarget("//evil.example", "http://localhost/profile", "localhost")).isEqualTo("/profile")
    }
}
