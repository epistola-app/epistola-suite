// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.guards

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The indexer on small fixtures: what it reads as a use, a non-literal call and bare text. */
class I18nIndexTest {
    private fun scan(html: String) = I18nIndex.scanTemplate("fixture.html", html)

    @Test
    fun `a key is found in an attribute, a fragment argument, a conditional and inlined text`() {
        val scan = scan(
            """
            <div th:replace="~{epistola-web/page-header :: page-header(pageTitle=#{ep.a.title}, pageDescription=#{ep.a.description})}"></div>
            <span th:text="${'$'}{ok} ? #{ep.a.yes(${'$'}{n})} : #{ep.a.no}"></span>
            <p>[[#{ep.a.inline}]]</p>
            """.trimIndent(),
        )

        assertEquals(setOf("ep.a.title", "ep.a.description", "ep.a.yes", "ep.a.no", "ep.a.inline"), scan.uses.map { it.key }.toSet())
        assertTrue(scan.nonLiteral.isEmpty())
    }

    @Test
    fun `a key built at runtime is a non-literal call site`() {
        val scan = scan("""<span th:text="#{${'$'}{key}}"></span><span th:text="#{ep.a.__${'$'}{x}__}"></span>""")

        assertEquals(2, scan.nonLiteral.size)
    }

    @Test
    fun `bare text is text no key or expression replaces`() {
        val scan = scan(
            """
            <h1>Quality</h1>
            <input placeholder="Search..." />
            <button title="Close">x</button>
            """.trimIndent(),
        )

        assertEquals(listOf("Quality", "placeholder=\"Search...\"", "title=\"Close\"", "x"), scan.bare.map { it.text })
    }

    @Test
    fun `a design-time default under th text, a keyed attribute, a script, a comment and a product name are not bare`() {
        val scan = scan(
            """
            <!--/* Quality findings */-->
            <h1 th:text="#{ep.a.title}">Quality</h1>
            <input th:placeholder="#{ep.a.search}" placeholder="Search..." />
            <button th:attr="title=#{ep.a.close}" title="Close"><span th:text="${'$'}{x}">x</span></button>
            <script>var text = "Hello";</script>
            <span>Epistola</span>
            <p th:replace="~{fragments/x :: y}">Replaced</p>
            <span>[[${'$'}{value}]] 12 / 3</span>
            """.trimIndent(),
        )

        assertEquals(emptyList(), scan.bare.map { it.text })
    }

    @Test
    fun `text inside an element that replaces its body is not bare, even deeper down`() {
        val scan = scan("""<button th:text="#{ep.a.x}"><span>Text</span></button><div>Real text</div>""")

        assertEquals(listOf("Real text"), scan.bare.map { it.text })
    }

    @Test
    fun `an unbalanced template is still read`() {
        val scan = scan("""<div><p th:text="#{ep.a.x}">a<br><span>Open</div>""")

        assertEquals(listOf("ep.a.x"), scan.uses.map { it.key })
    }

    @Test
    fun `declared enums are read with their constants`() {
        val source = """
            @ShownOnScreen
            enum class One { A, B_C }

            @ShownOnScreen
            enum class Two(val label: String?) {
                X(null),
                Y("y"),
                ;

                fun f() = Unit
            }

            enum class NotDeclared { Z }
        """.trimIndent()

        assertEquals(mapOf("One" to listOf("A", "B_C"), "Two" to listOf("X", "Y")), I18nIndex.declaredEnums(source))
    }

    @Test
    fun `a bundle name is split from its locale suffix`() {
        assertEquals("quality" to "en", I18nIndex.splitName("quality"))
        assertEquals("quality" to "nl", I18nIndex.splitName("quality_nl"))
        assertEquals("support-requests" to "nl-BE", I18nIndex.splitName("support-requests_nl_BE"))
    }

    @Test
    fun `comments are stripped, a URL in a string is not mistaken for one`() {
        val kotlin = I18nIndex.stripKotlinComments(
            """
            // t("ep.a.commented")
            /* UiText("ep.a.block") */
            val url = "http://x"; val k = "ep.a.real"
            """.trimIndent(),
        )

        assertTrue("ep.a.commented" !in kotlin && "ep.a.block" !in kotlin)
        assertTrue("ep.a.real" in kotlin)
    }

    @Test
    fun `the findings flag each way a bundle can be wrong`() {
        fun def(language: String, key: String, value: String = "x", bundle: String = "a") = KeyDefinition(bundle, language, "$bundle.properties", 1, key, value)
        val index = I18nIndex(
            definitions = listOf(
                def("en", "ep.a.ok"), def("nl", "ep.a.ok"),
                def("en", "ep.a.nodutch"),
                def("nl", "ep.a.noenglish"),
                def("en", "ep.b.wrongprefix"),
                def("en", "ep.a.apostrophe", "don't"),
                def("nl", "ep.error.NOT_A_CODE"), def("nl", "ep.error.REAL"),
                def("en", "ep.a.unused"),
            ),
            uses = listOf(KeyUse("ep.a.ok", "t.html", 1), KeyUse("ep.a.nodutch", "t.html", 2), KeyUse("ep.a.undefined", "t.html", 3), KeyUse("ep.b.wrongprefix", "t.html", 4), KeyUse("ep.a.apostrophe", "t.html", 5)),
            nonLiteralCalls = listOf(SourceSpot("x/Elsewhere.kt", 7, "t(key)")),
            declaredEnums = mapOf("E" to listOf("ONE")),
            errorCodes = setOf("REAL"),
            bareText = listOf(SourceSpot("a.html", 1, "Text"), SourceSpot("a.html", 2, "More"), SourceSpot("b.html", 1, "Text")),
        )
        val findings = I18nFindings(index, mapOf("a.html" to 1, "c.html" to 1))

        assertEquals(listOf("ep.a.undefined"), findings.usedNotDefined.map { it.key }.filter { it == "ep.a.undefined" })
        assertEquals(listOf("ep.a.noenglish"), findings.definedWithoutEnglish.map { it.key })
        assertEquals(setOf("ep.a.nodutch", "ep.b.wrongprefix", "ep.a.apostrophe", "ep.a.unused"), findings.missingInFinished.getValue("nl").map { it.key }.toSet())
        assertEquals(listOf("ep.b.wrongprefix"), findings.badPrefix.map { it.key })
        assertEquals(listOf("ep.a.apostrophe"), findings.singleApostrophe.map { it.key })
        assertEquals(listOf("ep.error.NOT_A_CODE"), findings.errorKeysUnknown.map { it.key })
        assertEquals(listOf("ep.a.unused"), findings.unused.map { it.key })
        assertEquals(listOf("ep.label.E.ONE (en)", "ep.label.E.ONE (nl)"), findings.enumLabelsMissing)
        assertEquals(1, findings.nonLiteralRefused.size)
        assertEquals(setOf("a.html: 2 bare texts, allowed 1", "b.html: 1 bare texts, allowed 0"), findings.bareOverBaseline.toSet())
        assertEquals(listOf("c.html: 0 bare texts, allowed 1"), findings.bareUnderBaseline)
    }

    @Test
    fun `a quoted brace is not an apostrophe, a doubled apostrophe is not one either`() {
        fun def(value: String) = KeyDefinition("a", "en", "a.properties", 1, "ep.a.x", value)
        fun flagged(value: String) = I18nFindings(I18nIndex(listOf(def(value)), emptyList(), emptyList(), emptyMap(), emptySet(), emptyList()), emptyMap()).singleApostrophe.size

        assertEquals(0, flagged("A '{'code, label'}' object"))
        assertEquals(0, flagged("Don''t"))
        assertEquals(1, flagged("Don't"))
    }
}
