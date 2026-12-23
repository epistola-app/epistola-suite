// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Which catalogs the switcher in the context bar lists (docs/workspace-shell.md): all of them while
 * they fit, and beyond that the current one, those opened last and those changed last (#1547).
 */
class CatalogSwitcherTest {

    private fun link(key: String, editable: Boolean = true, current: Boolean = false) = CatalogLink(key, key.replaceFirstChar { it.uppercase() }, editable, "/tenants/acme/catalogs/$key/browse", current)

    private fun keys(links: List<CatalogLink>) = links.map { it.key }

    @Test
    fun `lists every catalog while they fit`() {
        val all = listOf(link("a"), link("b"), link("c", current = true), link("d"))

        assertThat(WorkspaceBuilder.switcherCatalogs(all, opened = emptyList(), changed = emptyList())).isEqualTo(all)
    }

    @Test
    fun `beyond the limit lists the current catalog, then those opened last, then those changed last`() {
        val all = listOf("a", "b", "c", "d", "e", "f", "g").map { link(it, current = it == "f") }

        val shown = WorkspaceBuilder.switcherCatalogs(all, opened = listOf("f", "c"), changed = listOf("g", "c", "a"))

        assertThat(keys(shown)).containsExactly("a", "c", "f", "g")
    }

    @Test
    fun `keeps the usual order so the menu does not reshuffle`() {
        val all = listOf(link("alpha"), link("beta"), link("gamma"), link("delta"), link("ro", editable = false, current = true))

        val shown = WorkspaceBuilder.switcherCatalogs(all, opened = listOf("ro", "delta"), changed = listOf("beta"), limit = 3)

        assertThat(keys(shown)).containsExactly("beta", "delta", "ro")
    }

    @Test
    fun `fills up with the rest when little was opened or changed, and ignores catalogs that are gone`() {
        val all = listOf("a", "b", "c", "d", "e").map { link(it) }

        val shown = WorkspaceBuilder.switcherCatalogs(all, opened = listOf("removed"), changed = listOf("e"))

        assertThat(keys(shown)).containsExactly("a", "b", "c", "e")
    }
}
