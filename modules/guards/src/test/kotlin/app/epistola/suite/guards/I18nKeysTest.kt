// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.guards

import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

/**
 * The guard over the interface's message keys (ADR 0057 section 9, `.agents/rules/i18n.md`). It asserts
 * on [I18nIndex] through [I18nFindings], the same code `pnpm i18n:report` prints, so the two agree.
 *
 * Dutch is finished from the start: every pull request that adds text adds its Dutch, so there is no
 * count to fall and nothing for parallel pull requests to fight over. A language still being written is
 * listed in the report and not enforced; an operator keeps it from people with `epistola.i18n.ui.locales`.
 */
class I18nKeysTest {
    private val index = I18nIndex.build()
    private val findings = I18nFindings(index, I18nFindings.readAllowlist(), I18nFindings.readUnfinishedLanguages())

    private fun assertNone(problem: String, lines: List<Any>) = assertTrue(lines.isEmpty(), "$problem:\n" + lines.joinToString("\n") { "  $it" })

    @Test
    fun `the index sees the bundles, the templates and the Kotlin, so no rule passes on an empty scan`() {
        assertTrue(index.bundles.containsAll(listOf("common", "core", "app", "quality")), "bundles found: ${index.bundles}")
        assertTrue(index.definedIn("en").size > 100, "English keys found: ${index.definedIn("en").size}")
        assertTrue(index.uses.any { it.file.endsWith("quality/list.html") }, "no use found in the quality templates")
        assertTrue(index.uses.any { it.file.endsWith("CoreNavContributor.kt") }, "no use found in the Kotlin sources")
        assertTrue(index.declaredEnums.keys.containsAll(listOf("QualitySeverity", "EffectiveQualityStatus", "FeatureStage")), "declared enums: ${index.declaredEnums.keys}")
        assertTrue(index.errorCodes.size > 50, "error codes found: ${index.errorCodes.size}")
    }

    @Test
    fun `every key used is defined in English`() = assertNone("Keys used and not defined in English (add them to the bundle's English file)", findings.usedNotDefined.map { "${it.key} at ${it.file}:${it.line}" })

    @Test
    fun `no language has a key English lacks, ep error keys excepted`() = assertNone("Keys in a language and not in English (English is the base; errors are translated by code and exempt)", findings.definedWithoutEnglish.map { "${it.key} (${it.language}) at ${it.file}:${it.line}" })

    @Test
    fun `every finished language has every English key`() {
        findings.missingInFinished.forEach { (language, missing) ->
            assertNone("Keys missing in $language (every pull request that adds text adds its Dutch; docs/i18n-glossary.md)", missing.map { "${it.key} (${it.file}:${it.line})" })
        }
    }

    @Test
    fun `a key starts with ep and its bundle, or is a label or an error`() = assertNone("Keys with the wrong prefix (ep.<bundle>., ep.label. or ep.error.)", findings.badPrefix.map { "${it.key} in ${it.file}:${it.line}" })

    @Test
    fun `no key is defined twice`() = assertNone("Keys defined more than once", findings.duplicates)

    @Test
    fun `every key is used`() = assertNone("English keys nothing uses (a label counts when its enum is @ShownOnScreen)", findings.unused.map { "${it.key} at ${it.file}:${it.line}" })

    @Test
    fun `a declared enum has a label for every constant`() = assertNone("Declared enum constants without a label", findings.enumLabelsMissing)

    @Test
    fun `a key given at a call is a literal or belongs to a declared family`() = assertNone("Calls with a key the index cannot read (use a literal, or declare the family in I18nFindings.ALLOWED_NON_LITERAL with the reason)", findings.nonLiteralRefused.map { "${it.file}:${it.line} ${it.text}" })

    @Test
    fun `no message holds a single apostrophe`() = assertNone("Messages with a single ' (MessageFormat swallows it; write '')", findings.singleApostrophe.map { "${it.key} (${it.language}) at ${it.file}:${it.line}" })

    @Test
    fun `an error key names an existing validation code or problem type`() = assertNone("ep.error keys naming no code", findings.errorKeysUnknown.map { "${it.key} at ${it.file}:${it.line}" })

    @Test
    fun `no template holds more bare text than the allow-list grants`() {
        assertNone(
            "Bare text in a template, more than the allow-list grants (move it to the bundle: #{ep.<bundle>.…}, with its Dutch)",
            findings.bareOverBaseline,
        )
        assertNone(
            "Templates with less bare text than the allow-list grants: lower the baseline in ${I18nFindings.ALLOWLIST_PATH} so the ratchet stays tight",
            findings.bareUnderBaseline,
        )
    }

    @Test
    fun `the converted templates hold no bare text at all`() = assertNone("Converted templates with bare text", findings.cleanViolations)

    @Test
    fun `a template kept once per language has its Dutch twin, with the same landmarks`() {
        val landmark = Regex("""data-testid="([^"]+)"|th:fragment="([^"(]+)""")
        fun landmarks(path: java.nio.file.Path) = landmark.findAll(java.nio.file.Files.readString(path)).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList().sorted()
        for (english in I18nFindings.PER_LANGUAGE_TEMPLATES.keys) {
            val en = RepoSources.repoRoot.resolve(english)
            val nl = RepoSources.repoRoot.resolve(english.removeSuffix(".html") + "_nl.html")
            assertTrue(java.nio.file.Files.exists(nl), "$english has no Dutch twin at $nl")
            assertTrue(landmarks(en) == landmarks(nl), "$english and its Dutch twin differ in data-testid or fragment names")
        }
    }

    @Test
    fun `no Translator has a default and none is held by a data class, so text is translated at the edge`() {
        val tail = Regex("""[A-Za-z.]*Translator\s*(\?\s*)?=""")
        val problems = RepoSources.mainKotlinFiles().flatMap { file ->
            val source = java.nio.file.Files.readString(file)
            val name = RepoSources.repoRoot.relativize(file).toString()
            val defaults = tail.findAll(source).map { "$name: a Translator with a default value" }.toList()
            val held = Regex("""data class \w+\s*\(""").findAll(source).mapNotNull { match ->
                var depth = 1
                var at = match.range.last + 1
                while (at < source.length && depth > 0) {
                    when (source[at]) {
                        '(' -> depth++
                        ')' -> depth--
                    }
                    at++
                }
                "$name: a data class holding a Translator".takeIf { source.substring(match.range.last + 1, at).contains("Translator") }
            }.toList()
            defaults + held
        }
        assertNone("Translator rules (a view model returns UiText; the template or the handler's edge translates)", problems)
    }

    @Test
    fun `a key names what its text is for, in a short kebab-case name`() = assertNone(
        "Key names (shape ep.<bundle>.<area>.<purpose>: kebab-case, at most ${I18nFindings.MAX_SEGMENT_WORDS} words a segment, no trailing number, no repeated segment, at most ${I18nFindings.MAX_KEY_LENGTH} characters)",
        findings.keyNameProblems.map { (def, why) -> "${def.key} ($why) at ${def.file}:${def.line}" },
    )

    @Test
    fun `no handler puts a pageTitle in a model, the page template gives the tab its title`() = assertNone(
        "Production Kotlin putting \"pageTitle\" in a model (write a title fragment in the page template: <title th:fragment=\"title\" th:text=\"#{…}\">)",
        findings.pageTitleInModel,
    )

    @Test
    fun `a Translator is held only by an edge class on the allow-list`() = assertNone(
        "Files holding a Translator that are not on I18nFindings.TRANSLATOR_EDGES (put a UiText in the model and let the template resolve it; a JSON body a script shows is an edge, listed with its reason)",
        findings.translatorOutsideEdges,
    )

    @Test
    fun `no edge on the allow-list holds a Translator for nothing`() = assertNone(
        "I18nFindings.TRANSLATOR_EDGES entries whose file no longer holds a Translator (delete them)",
        findings.staleTranslatorEdges,
    )
}
