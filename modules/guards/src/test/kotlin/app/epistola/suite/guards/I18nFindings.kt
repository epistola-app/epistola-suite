// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.guards

import java.nio.file.Files

/**
 * What the key index says is wrong, as lists a guard asserts empty and `pnpm i18n:report` prints. One
 * computation for both, so the report and the guard never disagree (ADR 0057 section 9).
 */
internal class I18nFindings(val index: I18nIndex, val bareAllowlist: Map<String, Int>, val unfinishedLanguages: Set<String> = emptySet()) {

    /**
     * Languages that must have every English key: every language with a bundle, unless it is declared
     * unfinished in `i18n-unfinished-languages.txt` (still being written, listed in the report, not enforced).
     */
    val finishedLanguages: Set<String> = index.languages - "en" - unfinishedLanguages

    private val english = index.definedIn("en")

    /** Error translations are keyed by code and live in a language file only: English is at the throw site. */
    private fun isErrorKey(key: String) = key.startsWith(ERROR_PREFIX)

    /** A key a template or Kotlin file uses that English does not define. */
    val usedNotDefined: List<KeyUse> = index.uses.filter { it.key !in english && !isErrorKey(it.key) } +
        index.labelFamily.filter { it !in english }.map { KeyUse(it, "(declared enum label)", 0) }

    /** A key a language defines and English lacks, `ep.error.*` excepted. */
    val definedWithoutEnglish: List<KeyDefinition> = index.definitions.filter { it.language != "en" && it.key !in english && !isErrorKey(it.key) }

    /** For each finished language, the English keys it lacks. */
    val missingInFinished: Map<String, List<KeyDefinition>> = finishedLanguages.associateWith { language ->
        val has = index.definedIn(language).keys
        index.definitions.filter { it.language == "en" && it.key !in has }
    }

    /** Dutch (or any language) keys by bundle that English has but the language lacks, for the report. */
    fun missingByBundle(language: String): Map<String, List<String>> = (missingInFinished[language] ?: index.definitions.filter { it.language == "en" && it.key !in index.definedIn(language).keys })
        .groupBy({ it.bundle }, { it.key })

    /** A key not starting `ep.<bundle>.`, nor `ep.label.` or `ep.error.`. */
    val badPrefix: List<KeyDefinition> = index.definitions.filter {
        !(it.key.startsWith("ep.${it.bundle}.") || it.key.startsWith(LABEL_PREFIX) || isErrorKey(it.key))
    }

    /**
     * English keys whose name is not `ep.<bundle>.<area>.<purpose>`: a segment is kebab-case with at most
     * [MAX_SEGMENT_WORDS] words (a name, not a sentence), none ends in a number (`-0`, `-v-1`), none repeats the one
     * before it or the bundle, and the whole key is at most [MAX_KEY_LENGTH] characters. The enum label and error
     * families have their own shapes.
     */
    val keyNameProblems: List<Pair<KeyDefinition, String>> = index.definitions.filter { it.language == "en" && !it.key.startsWith(LABEL_PREFIX) && !isErrorKey(it.key) }
        .mapNotNull { def -> keyNameProblem(def)?.let { def to it } }

    private fun keyNameProblem(def: KeyDefinition): String? {
        val segments = def.key.removePrefix("ep.${def.bundle}.").split('.')
        val flat = def.bundle.replace("-", "")
        return when {
            def.key.length > MAX_KEY_LENGTH -> "longer than $MAX_KEY_LENGTH characters"
            segments.any { !SEGMENT.matches(it) } -> "a segment is not kebab-case"
            segments.any { it.split('-').size > MAX_SEGMENT_WORDS } -> "a segment is longer than $MAX_SEGMENT_WORDS words: name what the text is for, not the sentence"
            segments.any { POSITION.containsMatchIn(it) } -> "a segment ends in a number"
            segments.size > 1 && segments.first().replace("-", "") == flat -> "the area repeats the bundle"
            segments.zipWithNext().any { (a, b) -> a == b } -> "a segment repeats the one before it"
            else -> null
        }
    }

    /** A key defined twice in one language, across every bundle. */
    val duplicates: List<String> = index.definitions.groupBy { it.language to it.key }.filter { it.value.size > 1 }
        .map { (id, defs) -> "${id.second} (${id.first}): ${defs.joinToString { "${it.file}:${it.line}" }}" }

    /** An English key nothing uses. A label counts as used when its enum is declared. */
    val unused: List<KeyDefinition> = index.definitions.filter {
        it.language == "en" && !isErrorKey(it.key) && it.key !in index.usedKeys() && !isLabelExplanation(it.key)
    }

    /** `ep.label.<Enum>.<CONSTANT>.explanation`: the optional longer text of a declared label, read by `#labels.explain`. */
    private fun isLabelExplanation(key: String) = key.endsWith(".explanation") && key.removeSuffix(".explanation") in index.labelFamily

    /** A declared enum constant without a label in English or in a finished language. */
    val enumLabelsMissing: List<String> = index.declaredEnums.flatMap { (enum, constants) ->
        constants.flatMap { constant ->
            val key = "ep.label.$enum.$constant"
            (listOf("en") + finishedLanguages).filter { key !in index.definedIn(it) }.map { "$key ($it)" }
        }
    }

    /**
     * Production files that hold a Translator (a constructor parameter or a property) and are not on
     * [TRANSLATOR_EDGES]: a handler that holds one translates early, and its model should carry a UiText.
     */
    val translatorOutsideEdges: List<String> = RepoSources.mainKotlinFiles().map { RepoSources.relativize(it) to Files.readString(it) }
        .filter { (path, source) -> HOLDS_TRANSLATOR.containsMatchIn(source) && TRANSLATOR_EDGES.keys.none { path.endsWith(it) } }
        .map { it.first }

    /** [TRANSLATOR_EDGES] entries whose file no longer holds a Translator: delete them, so the list only shrinks. */
    val staleTranslatorEdges: List<String> = TRANSLATOR_EDGES.keys.filter { edge ->
        RepoSources.mainKotlinFiles().none { file -> RepoSources.relativize(file).endsWith(edge) && HOLDS_TRANSLATOR.containsMatchIn(Files.readString(file)) }
    }

    /** "pageTitle" put in a model by production Kotlin: the browser tab's title is the page template's `title` fragment. */
    val pageTitleInModel: List<String> = RepoSources.mainKotlinFiles().flatMap { file ->
        Files.readAllLines(file).withIndex().filter { PAGE_TITLE_IN_MODEL.containsMatchIn(it.value) && !it.value.trimStart().startsWith("*") && !it.value.trimStart().startsWith("//") }
            .map { "${RepoSources.relativize(file)}:${it.index + 1}" }
    }

    /** A call with a key that is not a literal, outside the places that declare why. */
    val nonLiteralRefused: List<SourceSpot> = index.nonLiteralCalls.filter { call -> ALLOWED_NON_LITERAL.keys.none { call.file.endsWith(it) } }

    /** A single apostrophe in a message: it would be swallowed by `MessageFormat`; a literal one is written doubled. */
    val singleApostrophe: List<KeyDefinition> = index.definitions.filter { SINGLE_APOSTROPHE.containsMatchIn(withoutQuotedBraces(it.value)) }

    /** `'{'` and `'}'` are how a message writes a literal brace; those quotes are not apostrophes. */
    private fun withoutQuotedBraces(value: String) = value.replace("'{'", "").replace("'}'", "")

    /** An `ep.error.` key that names no validation code or problem type. */
    val errorKeysUnknown: List<KeyDefinition> = index.definitions.filter { isErrorKey(it.key) && it.key.removePrefix(ERROR_PREFIX) !in index.errorCodes }

    /** Codes with no translation in [language], for the report: translations are optional. */
    fun errorCodesWithoutTranslation(language: String): List<String> = index.errorCodes.sorted().filter { "$ERROR_PREFIX$it" !in index.definedIn(language) }

    private val bareByFile: Map<String, Int> = index.bareText.filterNot { spot -> PER_LANGUAGE_TEMPLATES.keys.any { spot.file.endsWith(it) } || spot.file.endsWith("_nl.html") }.groupingBy { it.file }.eachCount()

    /** Files with more bare text than the allow-list grants. */
    val bareOverBaseline: List<String> = bareByFile.filter { (file, count) -> count > (bareAllowlist[file] ?: 0) }
        .map { (file, count) -> "$file: $count bare texts, allowed ${bareAllowlist[file] ?: 0}" }

    /** Files with less than the allow-list grants: lower the baseline, so the ratchet stays tight. */
    val bareUnderBaseline: List<String> = bareAllowlist.filter { (file, allowed) -> (bareByFile[file] ?: 0) < allowed }
        .map { (file, allowed) -> "$file: ${bareByFile[file] ?: 0} bare texts, allowed $allowed" }

    /** Templates that must hold no bare text, listed or not. */
    val cleanViolations: List<String> = CLEAN_TEMPLATES.flatMap { suffix ->
        index.bareText.filter { it.file.endsWith(suffix) }.map { "${it.file}:${it.line} \"${it.text}\"" } +
            bareAllowlist.keys.filter { it.endsWith(suffix) }.map { "$it is on the allow-list but must be clean" }
    }

    fun bareCounts(): Map<String, Int> = bareByFile.toSortedMap()

    companion object {
        const val ERROR_PREFIX = "ep.error."
        const val MAX_KEY_LENGTH = 80
        const val MAX_SEGMENT_WORDS = 4
        private val SEGMENT = Regex("[a-z0-9]+(-[a-z0-9]+)*")
        private val POSITION = Regex("(^|-)(v-)?\\d+$")
        const val LABEL_PREFIX = "ep.label."
        private val SINGLE_APOSTROPHE = Regex("""(?<!')'(?!')""")

        /**
         * The calls that take a key which is not a literal where they are written, and why that is sound.
         * Each is the other half of a literal elsewhere, or a declared family.
         */
        private val HOLDS_TRANSLATOR = Regex("""\b(val|var)\s+\w+\s*:\s*(?:[a-z][\w.]*\.)?Translator\b""")
        private val PAGE_TITLE_IN_MODEL = Regex("""(^|[^A-Za-z])(\"pageTitle\"\s+to\b|put\(\"pageTitle\")""")

        /**
         * The files that may hold a Translator, and why: each translates at an edge, where the text leaves for
         * something that cannot resolve a UiText (a JSON body a script shows, a header, a dialect, a log).
         * A handler shows text through a UiText in its model and the template; this list can only shrink,
         * because [staleTranslatorEdges] fails once an entry no longer needs it.
         */
        val TRANSLATOR_EDGES = mapOf(
            "epistola/src/main/kotlin/app/epistola/suite/config/UiExceptionFilter.kt" to "answers a failed request in the person's language before any page or handler runs",
            "epistola-core/src/main/kotlin/app/epistola/suite/i18n/ErrorTexts.kt" to "turns an ep.error.<code> into the message of a response or a UiText",
            "epistola-web/src/main/kotlin/app/epistola/suite/htmx/TextDialect.kt" to "#text.of: the template's door to a UiText",
            "epistola-web/src/main/kotlin/app/epistola/suite/htmx/LabelsDialect.kt" to "#labels: the template's door to an enum's label",
            "epistola-web/src/main/kotlin/app/epistola/suite/htmx/nav/NavMenuAggregator.kt" to "resolves the nav keys when the menu is built for a request",
            "epistola/src/main/kotlin/app/epistola/suite/forms/InteractiveFormHandler.kt" to "JSON problems the form script shows",
            "epistola/src/main/kotlin/app/epistola/suite/handlers/FontHandler.kt" to "JSON error body the upload script shows",
            "epistola/src/main/kotlin/app/epistola/suite/handlers/AssetHandler.kt" to "JSON error body the upload script shows",
            "epistola/src/main/kotlin/app/epistola/suite/handlers/CatalogListHandler.kt" to "JSON error body the catalog scripts show",
            "epistola/src/main/kotlin/app/epistola/suite/handlers/CatalogOrganiseHandler.kt" to "JSON message the organise script shows",
            "epistola/src/main/kotlin/app/epistola/suite/handlers/CodeListHandler.kt" to "JSON error body the code list script shows",
            "epistola-quality/src/main/kotlin/app/epistola/suite/quality/ui/QualityHandler.kt" to "JSON the editor's quality panel reads",
        )

        val ALLOWED_NON_LITERAL = mapOf(
            "epistola-core/src/main/kotlin/app/epistola/suite/i18n/Translator.kt" to "the Translator's own signature and delegation",
            "epistola-core/src/main/kotlin/app/epistola/suite/i18n/ErrorTexts.kt" to "ep.error.<code>, a declared family",
            "epistola-web/src/main/kotlin/app/epistola/suite/htmx/LabelsDialect.kt" to "ep.label.<Enum>.<CONSTANT>, a declared family",
            "epistola-web/src/main/kotlin/app/epistola/suite/htmx/TextDialect.kt" to "#text.of resolves a UiText, whose key was a literal where it was built",
            "epistola-web/src/main/kotlin/app/epistola/suite/htmx/FormBinder.kt" to "a field message names the field by the key of the label the form shows, a literal at the field() call",
            "epistola-web/src/main/kotlin/app/epistola/suite/htmx/UiText.kt" to "UiText.resolve resolves a UiText, whose key was a literal where it was built",
            "epistola-web/src/main/kotlin/app/epistola/suite/htmx/nav/NavMenuAggregator.kt" to "nav labels are keys, literal where the NavGroup/NavItem is built",
        )

        /**
         * Long prose kept as one template per language rather than one key per sentence: the English template and why.
         * Its Dutch twin is `<name>_nl.html`, served for `nl`; `PerLanguageTemplatesTest` holds the two together.
         */
        val PER_LANGUAGE_TEMPLATES = mapOf(
            "apps/epistola/src/main/resources/templates/help.html" to "the help page is documentation prose, read from the top, not UI text",
        )

        /** Templates that hold no bare text; every other template is on the allow-list as it was. */
        val CLEAN_TEMPLATES = listOf(
            "modules/epistola-quality/src/main/resources/templates/quality/list.html",
            "modules/epistola-quality/src/main/resources/templates/quality/detail.html",
            "modules/epistola-quality/src/main/resources/templates/quality/manual-form.html",
            "modules/epistola-quality/src/main/resources/templates/quality/settings.html",
            "modules/epistola-quality/src/main/resources/templates/quality/fragments/badges.html",
            "apps/epistola/src/main/resources/templates/layout/nav.html",
            "apps/epistola/src/main/resources/templates/fragments/footer.html",
            "apps/epistola/src/main/resources/templates/fragments/language-switch.html",
            "modules/epistola-web/src/main/resources/templates/epistola-web/page-header.html",
        )

        val ALLOWLIST_PATH = "modules/guards/src/test/resources/i18n-bare-text-allowlist.tsv"
        const val UNFINISHED_PATH = "modules/guards/src/test/resources/i18n-unfinished-languages.txt"

        /** The languages declared unfinished, one tag per line; none when the file is absent or empty. */
        fun readUnfinishedLanguages(): Set<String> {
            val file = RepoSources.repoRoot.resolve(UNFINISHED_PATH)
            if (!Files.exists(file)) return emptySet()
            return Files.readAllLines(file).map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
        }

        fun readAllowlist(): Map<String, Int> {
            val file = RepoSources.repoRoot.resolve(ALLOWLIST_PATH)
            if (!Files.exists(file)) return emptyMap()
            return Files.readAllLines(file).filter { it.isNotBlank() && !it.startsWith("#") }.associate {
                val (count, path) = it.split('\t', limit = 2)
                path to count.toInt()
            }
        }

        fun renderAllowlist(counts: Map<String, Int>): String = "# SPDX-FileCopyrightText: Epistola Nederland B.V.\n#\n# SPDX-License-Identifier: AGPL-3.0-only\n\n" +
            "# Bare text in templates, per file, as it was when the ratchet began (ADR 0057 section 9).\n" +
            "# A count may only fall: when a template is converted, lower or delete its line. Regenerate with\n" +
            "# `./gradlew :modules:guards:i18nReport -PwriteAllowlist=true`; it refuses to raise a count.\n" +
            counts.toSortedMap().entries.joinToString("") { "${it.value}\t${it.key}\n" }
    }
}
