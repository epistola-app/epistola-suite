// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.guards

import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A static script imports no module by an address written in it. Browsers keep every static file for
 * a year, and only an address the server renders (`@{/editor/schema-editor.js}`) carries the version
 * that makes them fetch a new one: a module named in a script stays the old one after an upgrade. Put
 * the address in a `data-*` attribute or a JSON island of the page, and import that.
 */
class StaticScriptImportTest {
    /** `import('…')`, `import '…'` and `import … from '…'` (or `export … from`), of any address in quotes or backticks. */
    private val literalImport = Regex("""\bimport\s*\(\s*(['"`])(.*?)\1|\bimport\s*(['"])(.*?)\3|\b(?:import|export)\b[^'"`;()]*?\bfrom\s*(['"])(.*?)\5""", RegexOption.DOT_MATCHES_ALL)

    /** Scripts that still import a module beside them by name; not to be added to. */
    private val known = setOf(
        "apps/epistola/src/main/resources/static/js/modules/session-monitor-boot.js: ./session-monitor.js",
        "modules/epistola-support-requests/src/main/resources/static/support-requests/support-requests.js: ./support-request-fab.js",
        "modules/epistola-support-requests/src/main/resources/static/support-requests/support-requests.js: ./support-request-screenshot.js",
    )

    @Test
    fun `a static script imports no module by a literal address`() {
        val scripts = RepoSources.uiAssetFiles().filter { "/src/main/resources/static/" in RepoSources.relativize(it) }
        assertTrue(scripts.size > 20, "Found only ${scripts.size} static scripts: the scan is broken, not the repository clean")

        val found = scripts.flatMap { path -> importsIn(Files.readString(path)).map { "${RepoSources.relativize(path)}: $it" } }.toSet()

        assertEquals(emptySet(), found - known, "Import the address the server renders, which carries the file's version: browsers keep a file named here for a year")
        assertEquals(emptySet(), known - found, "No longer imported: remove it from the known ones")
    }

    @Test
    fun `every form of import is recognised, and an address from the page is not one`() {
        assertEquals(listOf("/editor/a.js"), importsIn("const { a } = await import('/editor/a.js');"))
        assertEquals(listOf("./b.js"), importsIn("import { b } from './b.js';"))
        assertEquals(listOf("./c.js"), importsIn("import \"./c.js\";"))
        assertEquals(listOf("/editor/\${name}.js"), importsIn("import(`/editor/\${name}.js`)"))
        assertEquals(emptyList(), importsIn("await import(container.dataset.editorModuleUrl); // import('/editor/d.js')"))
    }

    private fun importsIn(script: String): List<String> = literalImport.findAll(RepoSources.stripComments(script))
        .map { match -> listOf(2, 4, 6).map { match.groupValues[it] }.first(String::isNotEmpty) }.toList()
}
