// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.guards

import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertTrue

/**
 * The template editor is a page of its own, outside the shell: its stylesheet and layout styles sit
 * in its `<head>`, and its body has its own class. The shell boosts every link, and a boosted
 * navigation swaps only the body's content, so an editor reached that way mounts without any of
 * them (#1513). Every link to the editor opts out with `hx-boost="false"`, as the template page's
 * links always did.
 */
class EditorLinksNotBoostedTest {

    @Test
    fun `every link to the template editor is a plain navigation`() {
        val violations = RepoSources.uiAssetFiles().filter { it.toString().endsWith(".html") }.flatMap { path ->
            Regex("""<a\b[^>]*>""").findAll(RepoSources.stripHtmlComments(Files.readString(path)))
                .filter { EDITOR_HREF.containsMatchIn(it.value) }
                .filterNot { "hx-boost=\"false\"" in it.value }
                .map { "${RepoSources.relativize(path)}: ${it.value.replace(Regex("\\s+"), " ")}" }
                .toList()
        }
        assertTrue(violations.isEmpty(), "Links to the editor without hx-boost=\"false\":\n" + violations.joinToString("\n"))
    }

    private companion object {
        /** The editor route (`…/variants/{variantId}/editor(…)`) or a handler-built `editorHref`. */
        val EDITOR_HREF = Regex("""th:href="[^"]*(/editor\(|\beditorHref\b)""")
    }
}
