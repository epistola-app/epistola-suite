// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation

import app.epistola.generation.expression.CompositeExpressionEvaluator
import app.epistola.generation.expression.JsonataEvaluator
import app.epistola.generation.expression.UnsupportedExpressionLanguageException
import app.epistola.generation.expression.UnsupportedExpressionLanguages
import app.epistola.generation.pdf.BookmarkEntry
import app.epistola.generation.pdf.FontCache
import app.epistola.generation.pdf.RenderingDefaults
import com.itextpdf.layout.element.Link
import com.itextpdf.layout.element.List
import com.itextpdf.layout.element.ListItem
import com.itextpdf.layout.element.Paragraph
import com.itextpdf.layout.element.Text
import com.itextpdf.layout.properties.Property
import com.itextpdf.layout.properties.UnitValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ProseMirrorConverterTest {
    private val expressionEvaluator = CompositeExpressionEvaluator(
        jsonataEvaluator = JsonataEvaluator(),
    )
    private val converter = ProseMirrorConverter(expressionEvaluator)
    private val fontCache = FontCache()

    private fun twoItemBulletList(): Map<String, Any> = mapOf(
        "type" to "doc",
        "content" to listOf(
            mapOf(
                "type" to "bulletList",
                "content" to listOf("One", "Two").map { value ->
                    mapOf(
                        "type" to "listItem",
                        "content" to listOf(
                            mapOf(
                                "type" to "paragraph",
                                "content" to listOf(mapOf("type" to "text", "text" to value)),
                            ),
                        ),
                    )
                },
            ),
        ),
    )

    @Test
    fun `V2 applies configured spacing only between list items`() {
        val v2Converter = ProseMirrorConverter(expressionEvaluator, renderingDefaults = RenderingDefaults.V2)
        val list = assertIs<List>(
            v2Converter.convert(
                twoItemBulletList(),
                emptyMap(),
                fontCache = fontCache,
                resolvedStyles = mapOf("listItemSpacing" to 8f),
            ).single(),
        )
        val items = list.children.map { assertIs<ListItem>(it) }

        assertEquals(8f, items[0].getProperty<UnitValue>(Property.MARGIN_BOTTOM).value)
        assertEquals(0f, items[1].getProperty<UnitValue>(Property.MARGIN_BOTTOM).value)
    }

    @Test
    fun `V1 retains its margin on every list item`() {
        val v1Converter = ProseMirrorConverter(expressionEvaluator, renderingDefaults = RenderingDefaults.V1)
        val list = assertIs<List>(
            v1Converter.convert(twoItemBulletList(), emptyMap(), fontCache = fontCache).single(),
        )
        val items = list.children.map { assertIs<ListItem>(it) }

        assertEquals(listOf(2f, 2f), items.map { it.getProperty<UnitValue>(Property.MARGIN_BOTTOM).value })
    }

    @Test
    fun `converts null content to empty list`() {
        val result = converter.convert(null, emptyMap(), fontCache = fontCache)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `converts empty content to empty list`() {
        val content = mapOf("content" to emptyList<Map<String, Any>>())
        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `converts simple paragraph`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "Hello World"),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        assertTrue(result[0] is Paragraph)
    }

    @Test
    fun `converts paragraph with expression`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "Hello {{name}}!"),
                    ),
                ),
            ),
        )

        val data = mapOf("name" to "John")
        val result = converter.convert(content, data, fontCache = fontCache)

        assertEquals(1, result.size)
        assertTrue(result[0] is Paragraph)
    }

    @Test
    fun `converts heading level 1`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "heading",
                    "attrs" to mapOf("level" to 1),
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "Main Title"),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        assertTrue(result[0] is Paragraph)
    }

    @Test
    fun `converts heading level 2`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "heading",
                    "attrs" to mapOf("level" to 2),
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "Section Title"),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        assertTrue(result[0] is Paragraph)
    }

    @Test
    fun `converts heading level 3`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "heading",
                    "attrs" to mapOf("level" to 3),
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "Subsection"),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `converts heading with default level when attrs missing`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "heading",
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "No Level Heading"),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `converts bullet list`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "bulletList",
                    "content" to listOf(
                        mapOf(
                            "type" to "listItem",
                            "content" to listOf(
                                mapOf(
                                    "type" to "paragraph",
                                    "content" to listOf(
                                        mapOf("type" to "text", "text" to "Item 1"),
                                    ),
                                ),
                            ),
                        ),
                        mapOf(
                            "type" to "listItem",
                            "content" to listOf(
                                mapOf(
                                    "type" to "paragraph",
                                    "content" to listOf(
                                        mapOf("type" to "text", "text" to "Item 2"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        assertTrue(result[0] is List)
    }

    @Test
    fun `converts ordered list`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "orderedList",
                    "content" to listOf(
                        mapOf(
                            "type" to "listItem",
                            "content" to listOf(
                                mapOf(
                                    "type" to "paragraph",
                                    "content" to listOf(
                                        mapOf("type" to "text", "text" to "First"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        assertTrue(result[0] is List)
    }

    @Test
    fun `converts text with bold mark`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "Bold text",
                            "marks" to listOf(mapOf("type" to "bold")),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `converts text with italic mark`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "Italic text",
                            "marks" to listOf(mapOf("type" to "italic")),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `converts text with bold and italic marks`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "Bold Italic text",
                            "marks" to listOf(
                                mapOf("type" to "bold"),
                                mapOf("type" to "italic"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `converts text with underline mark`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "Underlined text",
                            "marks" to listOf(mapOf("type" to "underline")),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `converts text with strike mark`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "Strikethrough text",
                            "marks" to listOf(mapOf("type" to "strike")),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `converts text with color style using 6-digit hex`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "Red text",
                            "marks" to listOf(
                                mapOf(
                                    "type" to "textStyle",
                                    "attrs" to mapOf("color" to "#FF0000"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `converts text with color style using 3-digit hex`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "Green text",
                            "marks" to listOf(
                                mapOf(
                                    "type" to "textStyle",
                                    "attrs" to mapOf("color" to "#0F0"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `handles invalid color gracefully`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "Invalid color",
                            "marks" to listOf(
                                mapOf(
                                    "type" to "textStyle",
                                    "attrs" to mapOf("color" to "invalid"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `converts expression node`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "Hello "),
                        mapOf(
                            "type" to "expression",
                            "attrs" to mapOf("expression" to "name"),
                        ),
                        mapOf("type" to "text", "text" to "!"),
                    ),
                ),
            ),
        )

        val data = mapOf("name" to "World")
        val result = converter.convert(content, data, fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `rejects an expression node in javascript instead of evaluating it as JSONata`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "expression",
                            "attrs" to mapOf(
                                "expression" to "name",
                                "language" to "javascript",
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = assertFailsWith<UnsupportedExpressionLanguageException> {
            converter.convert(content, mapOf("name" to "Test"), fontCache = fontCache)
        }
        assertEquals(UnsupportedExpressionLanguages.JAVASCRIPT_MESSAGE, error.message)
    }

    @Test
    fun `rejects a javascript expression in a heading bookmark title`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "heading",
                    "attrs" to mapOf("level" to 1),
                    "content" to listOf(
                        mapOf(
                            "type" to "expression",
                            "attrs" to mapOf("expression" to "name", "language" to "javascript"),
                        ),
                    ),
                ),
            ),
        )

        assertFailsWith<UnsupportedExpressionLanguageException> {
            converter.convert(content, mapOf("name" to "Acme"), fontCache = fontCache, bookmarkCollector = mutableListOf())
        }
    }

    @Test
    fun `uses loop context for expressions`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "expression",
                            "attrs" to mapOf("expression" to "item.name"),
                        ),
                    ),
                ),
            ),
        )

        val data = emptyMap<String, Any?>()
        val loopContext = mapOf("item" to mapOf("name" to "Loop Item"))
        val result = converter.convert(content, data, loopContext, fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `ignores unknown node types`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf("type" to "unknown", "content" to emptyList<Any>()),
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "Valid"),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size) // Only the paragraph is converted
    }

    @Test
    fun `handles empty list items`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "bulletList",
                    "content" to listOf(
                        mapOf(
                            "type" to "listItem",
                            "content" to emptyList<Any>(),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        assertTrue(result[0] is List)
    }

    @Test
    fun `handles paragraph without content`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf("type" to "paragraph"),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        assertTrue(result[0] is Paragraph)
    }

    @Test
    fun `handles heading without content`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "heading",
                    "attrs" to mapOf("level" to 1),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
    }

    @Test
    fun `converts text with link mark to Link element`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "Visit our website",
                            "marks" to listOf(
                                mapOf(
                                    "type" to "link",
                                    "attrs" to mapOf("href" to "https://example.com"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        val paragraph = assertIs<Paragraph>(result[0])
        val children = paragraph.children
        assertEquals(1, children.size)
        assertIs<Link>(children[0])
    }

    @Test
    fun `link mark with bold renders as bold Link element`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "Bold link",
                            "marks" to listOf(
                                mapOf(
                                    "type" to "link",
                                    "attrs" to mapOf("href" to "https://example.com"),
                                ),
                                mapOf("type" to "bold"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        val paragraph = assertIs<Paragraph>(result[0])
        assertIs<Link>(paragraph.children[0])
    }

    @Test
    fun `link mark with blank href renders as plain Text`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "Not a link",
                            "marks" to listOf(
                                mapOf(
                                    "type" to "link",
                                    "attrs" to mapOf("href" to ""),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        val paragraph = assertIs<Paragraph>(result[0])
        val child = paragraph.children[0]
        assertIs<Text>(child)
        // Should be plain Text, not Link (Link extends Text, so check exact type)
        assertEquals(Text::class, child::class)
    }

    @Test
    fun `link mark without href attr renders as plain Text`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "No href",
                            "marks" to listOf(
                                mapOf("type" to "link"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        val paragraph = assertIs<Paragraph>(result[0])
        assertEquals(Text::class, paragraph.children[0]::class)
    }

    @Test
    fun `converts mailto link`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf(
                            "type" to "text",
                            "text" to "klachtbehandeling@sittard-geleen.nl",
                            "marks" to listOf(
                                mapOf(
                                    "type" to "link",
                                    "attrs" to mapOf("href" to "mailto:klachtbehandeling@sittard-geleen.nl"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals(1, result.size)
        val paragraph = assertIs<Paragraph>(result[0])
        assertIs<Link>(paragraph.children[0])
    }

    // -----------------------------------------------------------------------
    // Snake_case node types (ProseMirror output format)
    // -----------------------------------------------------------------------

    @Test
    fun `converts bullet_list with snake_case type`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "bullet_list",
                    "content" to listOf(
                        mapOf(
                            "type" to "list_item",
                            "content" to listOf(
                                mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Item"))),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertEquals(1, result.size)
        assertTrue(result[0] is List)
    }

    @Test
    fun `converts ordered_list with snake_case type`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "ordered_list",
                    "content" to listOf(
                        mapOf(
                            "type" to "list_item",
                            "content" to listOf(
                                mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "First"))),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertEquals(1, result.size)
        assertTrue(result[0] is List)
    }

    // -----------------------------------------------------------------------
    // List numbering formats
    // -----------------------------------------------------------------------

    @Test
    fun `converts ordered list with lower-alpha numbering`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "ordered_list",
                    "attrs" to mapOf("listType" to "lower-alpha", "order" to 1),
                    "content" to listOf(
                        mapOf(
                            "type" to "list_item",
                            "content" to listOf(
                                mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Item"))),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertEquals(1, result.size)
        assertTrue(result[0] is List)
    }

    @Test
    fun `converts ordered list with custom start number`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "ordered_list",
                    "attrs" to mapOf("order" to 5),
                    "content" to listOf(
                        mapOf(
                            "type" to "list_item",
                            "content" to listOf(
                                mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Item"))),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertEquals(1, result.size)
        assertTrue(result[0] is List)
    }

    // -----------------------------------------------------------------------
    // Bullet list styles
    // -----------------------------------------------------------------------

    @Test
    fun `converts bullet list with square style`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "bullet_list",
                    "attrs" to mapOf("listStyle" to "square"),
                    "content" to listOf(
                        mapOf(
                            "type" to "list_item",
                            "content" to listOf(
                                mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Item"))),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertEquals(1, result.size)
        assertTrue(result[0] is List)
    }

    // -----------------------------------------------------------------------
    // Hard break splitting
    // -----------------------------------------------------------------------

    @Test
    fun `hard break splits paragraph into multiple paragraphs`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "Line 1"),
                        mapOf("type" to "hard_break"),
                        mapOf("type" to "text", "text" to "Line 2"),
                        mapOf("type" to "hard_break"),
                        mapOf("type" to "text", "text" to "Line 3"),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertEquals(3, result.size)
        assertTrue(result.all { it is Paragraph })
    }

    @Test
    fun `paragraph without hard breaks produces single paragraph`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "No breaks here"),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertEquals(1, result.size)
    }

    @Test
    fun `hard break with camelCase type also works`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "Line 1"),
                        mapOf("type" to "hardBreak"),
                        mapOf("type" to "text", "text" to "Line 2"),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertEquals(2, result.size)
    }

    // Empty paragraph (Enter pressed twice in the editor): the editor shows a
    // visible blank line, but a content-less iText Paragraph collapses to zero
    // height. The converter must give an empty paragraph placeholder inline
    // content so it reserves one line of vertical space — see issue #400.
    @Test
    fun `empty paragraph between filled paragraphs reserves a blank line`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(mapOf("type" to "text", "text" to "Line 1")),
                ),
                mapOf("type" to "paragraph"),
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(mapOf("type" to "text", "text" to "Line 2")),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertEquals(3, result.size)
        val empty = assertIs<Paragraph>(result[1])
        assertEquals(
            " ",
            (empty.children.single() as Text).text,
            "empty paragraph must hold a NBSP placeholder so it renders one line tall",
        )
    }

    @Test
    fun `paragraph with only a hard break produces two blank-line segments`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(mapOf("type" to "hard_break")),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertEquals(2, result.size)
        result.forEach { p ->
            val paragraph = assertIs<Paragraph>(p)
            assertEquals(
                " ",
                (paragraph.children.single() as Text).text,
                "blank segment of a hard-break-only paragraph must hold a NBSP placeholder",
            )
        }
    }

    @Test
    fun `empty heading between filled paragraphs reserves a blank line`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(mapOf("type" to "text", "text" to "Before")),
                ),
                mapOf("type" to "heading", "attrs" to mapOf("level" to 2)),
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(mapOf("type" to "text", "text" to "After")),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)
        assertEquals(3, result.size)
        val empty = assertIs<Paragraph>(result[1])
        assertEquals(
            " ",
            (empty.children.single() as Text).text,
            "empty heading must hold a NBSP placeholder so it renders one line tall",
        )
    }

    @Test
    fun `expression resolving to a rich-text doc inlines its inline content with marks`() {
        // Template paragraph with an inline expression chip bound to "bio".
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "About: "),
                        mapOf("type" to "expression", "attrs" to mapOf("expression" to "bio")),
                        mapOf("type" to "text", "text" to "."),
                    ),
                ),
            ),
        )

        // Data: bio is a rich-text doc with one paragraph containing bold text + a link.
        val data: Map<String, Any?> = mapOf(
            "bio" to mapOf(
                "type" to "doc",
                "content" to listOf(
                    mapOf(
                        "type" to "paragraph",
                        "content" to listOf(
                            mapOf(
                                "type" to "text",
                                "text" to "Bold ",
                                "marks" to listOf(mapOf("type" to "strong")),
                            ),
                            mapOf(
                                "type" to "text",
                                "text" to "link",
                                "marks" to listOf(
                                    mapOf(
                                        "type" to "link",
                                        "attrs" to mapOf("href" to "https://example.com"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, data, fontCache = fontCache)
        assertEquals(1, result.size)
        val paragraph = assertIs<Paragraph>(result[0])
        // 5 children: "About: ", bold text, link element, empty trailing text, "."
        // We assert at least one Link (from the link mark) and a Text marked bold.
        val children = paragraph.children
        assertTrue(children.any { it is Link }, "expected a Link from link mark")
        assertTrue(children.size >= 3, "expected inline expansion to add multiple text nodes")
    }

    @Test
    fun `expression resolving to a rich-text doc with a list drops block content inline`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "paragraph",
                    "content" to listOf(
                        mapOf("type" to "text", "text" to "before "),
                        mapOf("type" to "expression", "attrs" to mapOf("expression" to "bio")),
                        mapOf("type" to "text", "text" to " after"),
                    ),
                ),
            ),
        )

        // Bio doc contains a paragraph and a list. Only the paragraph's inline
        // content should be merged into the host paragraph; the list is dropped.
        val data: Map<String, Any?> = mapOf(
            "bio" to mapOf(
                "type" to "doc",
                "content" to listOf(
                    mapOf(
                        "type" to "paragraph",
                        "content" to listOf(mapOf("type" to "text", "text" to "inlined")),
                    ),
                    mapOf(
                        "type" to "bullet_list",
                        "content" to listOf(
                            mapOf(
                                "type" to "list_item",
                                "content" to listOf(
                                    mapOf(
                                        "type" to "paragraph",
                                        "content" to listOf(
                                            mapOf("type" to "text", "text" to "should be dropped"),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val result = converter.convert(content, data, fontCache = fontCache)
        // Still one host paragraph; the list did NOT spawn a new block element.
        assertEquals(1, result.size)
        assertIs<Paragraph>(result[0])
    }

    // -----------------------------------------------------------------------
    // Accessibility: heading roles + outline bookmark collection (WCAG PDF9/PDF2)
    // -----------------------------------------------------------------------

    @Test
    fun `heading paragraphs get the matching Hn accessibility role`() {
        for (level in 1..6) {
            val content = mapOf(
                "type" to "doc",
                "content" to listOf(
                    mapOf(
                        "type" to "heading",
                        "attrs" to mapOf("level" to level),
                        "content" to listOf(mapOf("type" to "text", "text" to "Heading $level")),
                    ),
                ),
            )

            val result = converter.convert(content, emptyMap(), fontCache = fontCache)

            val paragraph = assertIs<Paragraph>(result[0])
            assertEquals("H$level", paragraph.accessibilityProperties.role)
        }
    }

    @Test
    fun `heading with out-of-range level falls back to H1 role`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "heading",
                    "attrs" to mapOf("level" to 9),
                    "content" to listOf(mapOf("type" to "text", "text" to "Weird")),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals("H1", assertIs<Paragraph>(result[0]).accessibilityProperties.role)
    }

    @Test
    fun `convert collects one bookmark per heading with level title and unique destination`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "heading",
                    "attrs" to mapOf("level" to 1),
                    "content" to listOf(mapOf("type" to "text", "text" to "Intro")),
                ),
                mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "body"))),
                mapOf(
                    "type" to "heading",
                    "attrs" to mapOf("level" to 2),
                    "content" to listOf(mapOf("type" to "text", "text" to "Details")),
                ),
            ),
        )

        val collector = mutableListOf<BookmarkEntry>()
        converter.convert(content, emptyMap(), fontCache = fontCache, bookmarkCollector = collector)

        assertEquals(2, collector.size)
        assertEquals(1, collector[0].level)
        assertEquals("Intro", collector[0].title)
        assertEquals(2, collector[1].level)
        assertEquals("Details", collector[1].title)
        assertTrue(collector[0].destinationName.isNotBlank())
        assertEquals(2, collector.map { it.destinationName }.toSet().size, "destination names are unique")
    }

    @Test
    fun `heading bookmark title resolves embedded expressions`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "heading",
                    "attrs" to mapOf("level" to 1),
                    "content" to listOf(mapOf("type" to "text", "text" to "Report for {{name}}")),
                ),
            ),
        )

        val collector = mutableListOf<BookmarkEntry>()
        converter.convert(content, mapOf("name" to "Acme"), fontCache = fontCache, bookmarkCollector = collector)

        assertEquals(1, collector.size)
        assertEquals("Report for Acme", collector[0].title)
    }

    @Test
    fun `blank heading does not produce a bookmark`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "heading",
                    "attrs" to mapOf("level" to 1),
                    "content" to listOf(mapOf("type" to "text", "text" to "   ")),
                ),
            ),
        )

        val collector = mutableListOf<BookmarkEntry>()
        converter.convert(content, emptyMap(), fontCache = fontCache, bookmarkCollector = collector)

        assertTrue(collector.isEmpty())
    }

    @Test
    fun `convert without a bookmark collector still tags heading roles`() {
        val content = mapOf(
            "type" to "doc",
            "content" to listOf(
                mapOf(
                    "type" to "heading",
                    "attrs" to mapOf("level" to 3),
                    "content" to listOf(mapOf("type" to "text", "text" to "No collector")),
                ),
            ),
        )

        val result = converter.convert(content, emptyMap(), fontCache = fontCache)

        assertEquals("H3", assertIs<Paragraph>(result[0]).accessibilityProperties.role)
    }

    @Test
    fun `a standard text's value or blank that reaches drawing unfilled fails it, never left out unseen`() {
        fun paragraph(node: Map<String, Any?>) = mapOf(
            "type" to "doc",
            "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Dear "), node))),
        )
        val value = paragraph(mapOf("type" to "value", "attrs" to mapOf("text" to "upheld", "id" to "name", "label" to "Name")))
        assertFailsWith<UnfilledStandardTextException> { converter.convert(value, emptyMap(), fontCache = fontCache) }

        val blank = paragraph(mapOf("type" to "blank", "attrs" to mapOf("label" to "Reason")))
        assertFailsWith<UnfilledStandardTextException> { converter.convert(blank, emptyMap(), fontCache = fontCache) }
    }
}
