// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.guards

import org.attoparser.ParseException
import org.attoparser.config.ParseConfiguration
import org.attoparser.simple.AbstractSimpleMarkupHandler
import org.attoparser.simple.SimpleMarkupParser
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/** A message in a bundle: [language] is `en` for the suffix-less file, else the tag (`nl`). */
internal data class KeyDefinition(val bundle: String, val language: String, val file: String, val line: Int, val key: String, val value: String)

/** A place a key is used: a template attribute or text, or a key-shaped string literal in Kotlin. */
internal data class KeyUse(val key: String, val file: String, val line: Int)

/** A call that takes a key which is not a literal (so no index can follow it), or a bare text in a template. */
internal data class SourceSpot(val file: String, val line: Int, val text: String)

/**
 * Every message of the UI and every use of one, read off the sources (ADR 0057 section 9). The guard
 * ([I18nKeysTest]) and `pnpm i18n:report` both assert on this one index, so they never disagree.
 *
 * Keys are literals where they are used, so a use is findable:
 * - templates are read with Thymeleaf's own parser (attoparser), and a `#{key}` in any attribute value
 *   (a fragment argument such as `pageTitle=#{ep.x}` included) or in text is a use;
 * - in Kotlin every string literal shaped like a key (`"ep.<bundle>.<name>"`) is a use, which covers
 *   `UiText("…")`, `translator.t("…")` and the keys nav contributors hand over;
 * - runtime-built keys are allowed only as the declared families: `ep.label.<Enum>.<CONSTANT>` for
 *   `@ShownOnScreen` enums and `ep.error.<code>` for validation codes and problem types.
 */
internal class I18nIndex(
    val definitions: List<KeyDefinition>,
    val uses: List<KeyUse>,
    val nonLiteralCalls: List<SourceSpot>,
    val declaredEnums: Map<String, List<String>>,
    val errorCodes: Set<String>,
    val bareText: List<SourceSpot>,
) {
    /** The `ep.label.*` keys the declared enums expand to. */
    val labelFamily: Set<String> = declaredEnums.flatMap { (enum, constants) -> constants.map { "ep.label.$enum.$it" } }.toSet()

    val bundles: Set<String> = definitions.map { it.bundle }.toSortedSet()
    val languages: Set<String> = definitions.map { it.language }.toSortedSet()

    fun definedIn(language: String): Map<String, List<KeyDefinition>> = definitions.filter { it.language == language }.groupBy { it.key }

    fun usedKeys(): Set<String> = uses.map { it.key }.toSet() + labelFamily

    companion object {
        /** A key as written: `ep.`, a bundle or `label`/`error`, then the rest. */
        val KEY_LITERAL = Regex(""""(ep\.[a-z][a-z0-9-]*\.[A-Za-z0-9._-]*[A-Za-z0-9])"""")

        private val MESSAGE_EXPRESSION = Regex("""#\{\s*([^}(]*)""")
        private val VALID_KEY = Regex("""^ep\.[a-z][a-z0-9-]*\.[A-Za-z0-9._-]*[A-Za-z0-9]$""")

        /** Calls whose first key argument must be a literal; the receiver does not matter, the name does. */
        private val KEY_CALLS = Regex("""\b(UiText|tOrNull|t)\(\s*(?:locale\s*,\s*)?([^)\n]{0,200})""")

        fun build(): I18nIndex {
            val definitions = RepoSources.i18nBundleFiles().flatMap { readBundle(it) }
            val uses = mutableListOf<KeyUse>()
            val nonLiteral = mutableListOf<SourceSpot>()
            val bare = mutableListOf<SourceSpot>()

            RepoSources.uiAssetFiles().filter { it.name.endsWith(".html") }.forEach { template ->
                val scan = scanTemplate(RepoSources.relativize(template), Files.readString(template))
                uses += scan.uses
                nonLiteral += scan.nonLiteral
                bare += scan.bare
            }

            val enums = mutableMapOf<String, List<String>>()
            RepoSources.mainKotlinFiles().forEach { file ->
                val relative = RepoSources.relativize(file)
                val source = stripKotlinComments(Files.readString(file))
                val lines = source.lines()
                lines.forEachIndexed { index, line ->
                    KEY_LITERAL.findAll(line).forEach { uses += KeyUse(it.groupValues[1], relative, index + 1) }
                    KEY_CALLS.findAll(line).forEach { call ->
                        // A call split after its opening parenthesis puts the key on the next line.
                        val argument = call.groupValues[2].trim().ifEmpty { lines.getOrNull(index + 1)?.trim().orEmpty() }
                        // A declaration or a signature (`fun t(key: String`), not a call.
                        val before = line.substring(0, call.range.first)
                        if (before.trimEnd().endsWith("fun") || before.contains("class ")) return@forEach
                        if (!argument.startsWith("\"") || !KEY_LITERAL.containsMatchIn(argument)) {
                            nonLiteral += SourceSpot(relative, index + 1, line.trim())
                        }
                    }
                }
                enums += declaredEnums(source)
            }

            return I18nIndex(definitions, uses, nonLiteral, enums, errorCodes(), bare)
        }

        /** `key=value` lines with their line numbers; comments, blanks and continuation lines are skipped. */
        fun readBundle(path: Path): List<KeyDefinition> {
            val (bundle, language) = splitName(path.name.removeSuffix(".properties"))
            val relative = RepoSources.relativize(path)
            val out = mutableListOf<KeyDefinition>()
            var continued = false
            Files.readAllLines(path, Charsets.UTF_8).forEachIndexed { index, raw ->
                if (continued) {
                    continued = raw.endsWith("\\") && !raw.endsWith("\\\\")
                    return@forEachIndexed
                }
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) return@forEachIndexed
                val at = line.indexOf('=')
                val key = if (at < 0) line else line.substring(0, at).trim()
                val value = if (at < 0) "" else line.substring(at + 1).trim()
                continued = value.endsWith("\\") && !value.endsWith("\\\\")
                out += KeyDefinition(bundle, language, relative, index + 1, key, value)
            }
            return out
        }

        /** `support-requests_nl` is bundle `support-requests` in `nl`; a name without a locale suffix is English. */
        fun splitName(base: String): Pair<String, String> {
            val match = Regex("""^(.+?)_([a-z]{2,3}(?:_[A-Z]{2})?)$""").matchEntire(base) ?: return base to "en"
            return match.groupValues[1] to match.groupValues[2].replace('_', '-')
        }

        class TemplateScan(val uses: List<KeyUse>, val nonLiteral: List<SourceSpot>, val bare: List<SourceSpot>)

        /** Attributes whose literal value is shown to a person, so a literal one is text to be moved to a bundle. */
        private val TEXT_ATTRIBUTES = setOf("placeholder", "title", "aria-label", "alt", "label")

        /** Thymeleaf attributes that replace what is written inside the element, so its text is only a design-time default. */
        private val REPLACES_BODY = setOf("th:text", "th:utext", "th:remove", "th:replace", "th:insert", "th:include")

        /** Product names are not translated. */
        private val NOT_TRANSLATED = setOf("Epistola")

        fun scanTemplate(file: String, html: String): TemplateScan {
            val uses = mutableListOf<KeyUse>()
            val nonLiteral = mutableListOf<SourceSpot>()
            val bare = mutableListOf<SourceSpot>()

            fun keysIn(text: String, line: Int) {
                MESSAGE_EXPRESSION.findAll(text).forEach { match ->
                    val key = match.groupValues[1].trim()
                    if (VALID_KEY.matches(key)) uses += KeyUse(key, file, line) else nonLiteral += SourceSpot(file, line, "#{$key…}")
                }
            }

            // One entry per open element: does it replace its body, or hold script or style.
            val stack = ArrayDeque<Pair<String, Boolean>>()

            fun attributes(name: String, attrs: Map<String, String>?, line: Int) {
                val map = attrs.orEmpty()
                map.values.forEach { keysIn(it, line) }
                TEXT_ATTRIBUTES.filter { it in map && "th:$it" !in map && "th:attr" !in map }.forEach { attribute ->
                    val value = map.getValue(attribute)
                    if (hasLetters(value) && value.trim() !in NOT_TRANSLATED) bare += SourceSpot(file, line, "$attribute=\"${value.trim()}\"")
                }
            }

            val handler = object : AbstractSimpleMarkupHandler() {
                override fun handleStandaloneElement(elementName: String, attributes: Map<String, String>?, minimized: Boolean, line: Int, col: Int) {
                    attributes(elementName, attributes, line)
                }

                override fun handleOpenElement(elementName: String, attributes: Map<String, String>?, line: Int, col: Int) {
                    attributes(elementName, attributes, line)
                    val replaces = attributes.orEmpty().keys.any { it in REPLACES_BODY } || elementName in setOf("script", "style")
                    stack.addLast(elementName to replaces)
                }

                override fun handleCloseElement(elementName: String, line: Int, col: Int) {
                    val at = stack.indexOfLast { it.first == elementName }
                    if (at >= 0) while (stack.size > at) stack.removeLast()
                }

                override fun handleText(buffer: CharArray, offset: Int, len: Int, line: Int, col: Int) {
                    val text = String(buffer, offset, len)
                    keysIn(text, line)
                    if (stack.any { it.second }) return
                    val shown = text.replace(Regex("""\[\[.*?]]|\[\(.*?\)]""", RegexOption.DOT_MATCHES_ALL), "")
                    if (hasLetters(shown) && shown.trim() !in NOT_TRANSLATED) bare += SourceSpot(file, line, shown.trim().replace(Regex("""\s+"""), " ").take(80))
                }
            }
            val config = ParseConfiguration.htmlConfiguration().apply {
                elementBalancing = ParseConfiguration.ElementBalancing.NO_BALANCING
                isNoUnmatchedCloseElementsRequired = false
                uniqueRootElementPresence = ParseConfiguration.UniqueRootElementPresence.NOT_VALIDATED
            }
            try {
                SimpleMarkupParser(config).parse(StringReader(html), handler)
            } catch (e: ParseException) {
                error("$file: not readable as a template: ${e.message}")
            }
            return TemplateScan(uses, nonLiteral, bare)
        }

        private fun hasLetters(text: String) = text.any { it.isLetter() }

        /** Block comments and whole-line comments; a trailing `//` is left alone, since a URL in a string holds one. */
        fun stripKotlinComments(source: String): String {
            val withoutBlocks = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL).replace(source) { "\n".repeat(it.value.count { c -> c == '\n' }) }
            return withoutBlocks.lineSequence().joinToString("\n") { if (it.trimStart().startsWith("//")) "" else it }
        }

        /** `@ShownOnScreen enum class Name { A, B }` -> `Name` to its constants. */
        fun declaredEnums(source: String): Map<String, List<String>> {
            val out = mutableMapOf<String, List<String>>()
            Regex("""@ShownOnScreen\s+(?:[a-z]+\s+)*enum class (\w+)""").findAll(source).forEach { match ->
                val open = source.indexOf('{', match.range.last)
                if (open < 0) return@forEach
                var depth = 0
                val entries = mutableListOf<String>()
                val current = StringBuilder()
                var i = open + 1
                loop@ while (i < source.length) {
                    val c = source[i]
                    when {
                        c == '(' || c == '{' -> {
                            depth++
                            current.append(c)
                        }

                        c == ')' || (c == '}' && depth > 0) -> {
                            depth--
                            current.append(c)
                        }

                        c == '}' -> {
                            entries += current.toString()
                            break@loop
                        }

                        c == ',' && depth == 0 -> {
                            entries += current.toString()
                            current.setLength(0)
                        }

                        c == ';' && depth == 0 -> {
                            entries += current.toString()
                            break@loop
                        }

                        else -> current.append(c)
                    }
                    i++
                }
                out[match.groupValues[1]] = entries.mapNotNull { Regex("""^\s*([A-Z][A-Z0-9_]*)\b""").find(it)?.groupValues?.get(1) }
            }
            return out
        }

        /** The codes an `ep.error.<code>` key may name: validation codes by wire value, and problem types. */
        fun errorCodes(): Set<String> {
            val codes = mutableSetOf<String>()
            RepoSources.mainKotlinFiles().forEach { file ->
                val source = Files.readString(file)
                if (file.name == "ValidationCode.kt") {
                    Regex("""^\s*[A-Z][A-Z0-9_]*\("([A-Z0-9_]+)"\)""", RegexOption.MULTILINE).findAll(source).forEach { codes += it.groupValues[1] }
                }
                if (file.name == "ProblemDetails.kt") {
                    Regex("""problem\("([A-Z0-9_]+)"""").findAll(source).forEach { codes += it.groupValues[1] }
                }
            }
            return codes
        }
    }
}
