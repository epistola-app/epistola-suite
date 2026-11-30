// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.guards

import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertTrue

/**
 * Every time on screen is shown in the reader's time zone (ADR 0058): the server writes it in UTC
 * through `ep:time` / `ep:time-title`, and `local-time.js` rewrites it. A time formatted any other
 * way reaches the page in the server's zone, unlabelled, and the script never sees it.
 */
class ScreenTimeUsageTest {

    @Test
    fun `no template formats a time itself`() {
        val violations = RepoSources.uiAssetFiles().filter { it.toString().endsWith(".html") }.flatMap { path ->
            RepoSources.stripHtmlComments(Files.readString(path)).lineSequence().withIndex()
                .filter { line -> TEMPLATE_FORMATTERS.any { it in line.value } }
                .map { "${RepoSources.relativize(path)}:${it.index + 1}: ${it.value.trim()}" }
                .toList()
        }
        assertTrue(
            violations.isEmpty(),
            "Templates formatting a time with #temporals, #dates or #calendars (write it with ep:time=\"\${…}\" or ep:time-title, and ep:time-format; docs/ui-i18n.md):\n" +
                violations.joinToString("\n"),
        )
    }

    @Test
    fun `no UI code formats a time for the screen`() {
        val violations = RepoSources.mainKotlinFiles().filter { isUiCode(RepoSources.relativize(it)) }.flatMap { path ->
            Files.readAllLines(path).withIndex()
                .filter { PATTERN_FORMATTER.containsMatchIn(it.value) && !it.value.trimStart().startsWith("*") && !it.value.trimStart().startsWith("//") }
                .map { "${RepoSources.relativize(path)}:${it.index + 1}: ${it.value.trim()}" }
                .filterNot { line -> ALLOWED.keys.any { line.startsWith(it) } }
        }
        assertTrue(
            violations.isEmpty(),
            "UI code formatting a time with a pattern (hand the instant to the template and write it with ep:time; " +
                "a pattern that is not for the screen goes on ScreenTimeUsageTest.ALLOWED with its reason):\n" + violations.joinToString("\n"),
        )
    }

    private fun isUiCode(path: String): Boolean = "/src/main/kotlin/" in path && ("/handlers/" in path || "/ui/" in path || "/htmx/" in path) &&
        !path.endsWith("/htmx/ScreenTime.kt")

    private companion object {
        /** Thymeleaf's own ways to format a time, each in the server's zone. */
        val TEMPLATE_FORMATTERS = listOf("#temporals.", "#dates.", "#calendars.")

        val PATTERN_FORMATTER = Regex("""DateTimeFormatter\s*\.\s*ofPattern\(""")

        /** UI files that may build a pattern formatter, each for something that is not a time on screen. */
        val ALLOWED: Map<String, String> = emptyMap()
    }
}
