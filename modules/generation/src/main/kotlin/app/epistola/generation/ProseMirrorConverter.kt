// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation

import app.epistola.catalog.protocol.FontRef
import app.epistola.generation.expression.CompositeExpressionEvaluator
import app.epistola.generation.expression.ExpressionEvaluator
import app.epistola.generation.expression.UnsupportedExpressionLanguages
import app.epistola.generation.marking.Traced
import app.epistola.generation.pdf.BookmarkEntry
import app.epistola.generation.pdf.MarkerColumnListRenderer
import app.epistola.generation.pdf.RenderMarking
import app.epistola.generation.pdf.RenderingDefaults
import app.epistola.generation.pdf.StyleApplicator
import app.epistola.generation.pdf.TextCleanup
import app.epistola.template.model.ExpressionLanguage
import com.itextpdf.kernel.colors.DeviceRgb
import com.itextpdf.kernel.pdf.action.PdfAction
import com.itextpdf.kernel.pdf.tagging.StandardRoles
import com.itextpdf.layout.element.IBlockElement
import com.itextpdf.layout.element.Link
import com.itextpdf.layout.element.List
import com.itextpdf.layout.element.ListItem
import com.itextpdf.layout.element.Paragraph
import com.itextpdf.layout.element.Text
import com.itextpdf.layout.properties.ListNumberingType
import com.itextpdf.layout.properties.ListSymbolPosition
import com.itextpdf.layout.properties.Property

/**
 * Converts ProseMirror JSON content to iText PDF elements.
 *
 * ProseMirror JSON structure:
 * {
 *   "type": "doc",
 *   "content": [
 *     { "type": "paragraph", "content": [...] },
 *     { "type": "heading", "attrs": { "level": 1 }, "content": [...] },
 *     ...
 *   ]
 * }
 *
 * Inline content structure:
 * { "type": "text", "text": "Hello", "marks": [{ "type": "bold" }] }
 * { "type": "expression", "attrs": { "expression": "customer.name" } }
 */
class ProseMirrorConverter(
    private val expressionEvaluator: CompositeExpressionEvaluator,
    private val defaultLanguage: ExpressionLanguage = ExpressionLanguage.jsonata,
    private val renderingDefaults: RenderingDefaults = RenderingDefaults.CURRENT,
    /** Clean up characters no font draws ([TextCleanup]) in every string this converter sets. */
    private val cleanUpText: Boolean = false,
    /** Marks where data is missing, invalid or used; null in every render but a marked preview. */
    private val marking: RenderMarking? = null,
    /** The data all converted content comes from, when it is not the template's own text. */
    private val shown: Traced? = null,
    /** Converts a value supplied as data rather than template text: see [forSuppliedValues]. */
    private val suppliedValue: Boolean = false,
) {
    /** This converter for content that is itself the value [outcome], such as a bound rich text. */
    internal fun showing(outcome: Traced?): ProseMirrorConverter = if (outcome == null) this else ProseMirrorConverter(expressionEvaluator, defaultLanguage, renderingDefaults, cleanUpText, marking, outcome, suppliedValue)

    /** [text] as it is set in the PDF: cleaned up ([TextCleanup]) when this render does that. */
    fun renderable(text: String): String = if (cleanUpText) TextCleanup.clean(text) else text

    /**
     * This converter for rich text supplied as data, such as the value a Rich Text Variable shows.
     * Its text is printed as written, and an expression node, which its schema does not allow, is
     * left out: `{{…}}` typed by whoever wrote the value must not read the document's data (#1564).
     * Only template text evaluates expressions.
     */
    val forSuppliedValues: ProseMirrorConverter by lazy {
        if (suppliedValue) this else ProseMirrorConverter(expressionEvaluator, defaultLanguage, renderingDefaults, cleanUpText, marking, shown, suppliedValue = true)
    }

    /**
     * Converts ProseMirror JSON content to a list of iText block elements.
     *
     * @param resolvedStyles Resolved style cascade for the parent text node.
     *   ProseMirrorConverter reads properties like `lineHeight` from this map
     *   and applies them to generated paragraphs/headings.
     */
    fun convert(
        content: Map<String, Any>?,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?> = emptyMap(),
        fontCache: app.epistola.generation.pdf.FontCache,
        resolvedStyles: Map<String, Any> = emptyMap(),
        bookmarkCollector: MutableList<BookmarkEntry>? = null,
    ): kotlin.collections.List<IBlockElement> {
        if (content == null) return emptyList()

        @Suppress("UNCHECKED_CAST")
        val nodes = content["content"] as? kotlin.collections.List<Map<String, Any>> ?: return emptyList()

        return nodes.flatMap { node -> convertNode(node, data, loopContext, fontCache, resolvedStyles, bookmarkCollector) }
    }

    private fun convertNode(
        node: Map<String, Any>,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?>,
        fontCache: app.epistola.generation.pdf.FontCache,
        resolvedStyles: Map<String, Any>,
        bookmarkCollector: MutableList<BookmarkEntry>?,
    ): kotlin.collections.List<IBlockElement> {
        val type = node["type"] as? String ?: return emptyList()

        val face = FaceContext.from(resolvedStyles)
        return when (type) {
            "paragraph" -> convertParagraph(node, data, loopContext, fontCache, resolvedStyles, face)
            "heading" -> convertHeading(node, data, loopContext, fontCache, resolvedStyles, bookmarkCollector, face)
            "bulletList", "bullet_list" -> listOf(convertBulletList(node, data, loopContext, fontCache, resolvedStyles, face))
            "orderedList", "ordered_list" -> listOf(convertOrderedList(node, data, loopContext, fontCache, resolvedStyles, face))
            else -> emptyList()
        }
    }

    /**
     * The font face the surrounding text node resolves to: the selected
     * family ([ref]) plus the base CSS [weight]/[italic] from the resolved
     * style cascade. Rich-text marks and headings derive their effective
     * face from this so bold/italic and headings render in the *selected*
     * family (via [app.epistola.generation.pdf.FontCache.font]) instead of
     * the built-in Liberation/Helvetica fallback.
     */
    private data class FaceContext(val ref: FontRef?, val baseWeight: Int, val baseItalic: Boolean) {
        companion object {
            fun from(resolvedStyles: Map<String, Any>): FaceContext = FaceContext(
                ref = StyleApplicator.parseFontRef(resolvedStyles["fontFamily"]),
                baseWeight = StyleApplicator.parseFontWeight(resolvedStyles["fontWeight"]),
                baseItalic = resolvedStyles["fontStyle"] == "italic",
            )
        }
    }

    /**
     * Converts a paragraph node, splitting at hard breaks into separate Paragraph elements.
     * Only the last paragraph gets marginBottom spacing.
     */
    private fun convertParagraph(
        node: Map<String, Any>,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?>,
        fontCache: app.epistola.generation.pdf.FontCache,
        resolvedStyles: Map<String, Any>,
        face: FaceContext,
    ): kotlin.collections.List<Paragraph> {
        @Suppress("UNCHECKED_CAST")
        val content = node["content"] as? kotlin.collections.List<Map<String, Any>> ?: emptyList()
        return renderHardBreakSegments(content, data, loopContext, fontCache, face) { paragraph, index, lastIndex ->
            applyTextStyles(paragraph, resolvedStyles)
            // Hard break lines: no spacing between them, only the last gets paragraph margin
            paragraph.setMarginTop(0f)
            paragraph.setMarginBottom(if (index == lastIndex) renderingDefaults.paragraphMarginBottom else 0f)
        }
    }

    private fun convertHeading(
        node: Map<String, Any>,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?>,
        fontCache: app.epistola.generation.pdf.FontCache,
        resolvedStyles: Map<String, Any>,
        bookmarkCollector: MutableList<BookmarkEntry>?,
        face: FaceContext,
    ): kotlin.collections.List<Paragraph> {
        @Suppress("UNCHECKED_CAST")
        val attrs = node["attrs"] as? Map<String, Any>
        val level = (attrs?.get("level") as? Number)?.toInt() ?: 1
        val fontSize = renderingDefaults.headingFontSize(level)
        val marginVertical = renderingDefaults.headingMargin(level)
        val headingRole = getHeadingRole(level)

        @Suppress("UNCHECKED_CAST")
        val content = node["content"] as? kotlin.collections.List<Map<String, Any>> ?: emptyList()

        // Collect a single outline/bookmark entry for the whole heading (WCAG PDF2).
        // The destination is anchored on the first segment so the bookmark
        // navigates to the heading's actual page.
        val headingText = if (bookmarkCollector != null) extractPlainText(content, data, loopContext) else ""
        val destinationName = if (bookmarkCollector != null && headingText.isNotBlank()) {
            "h_${bookmarkCollector.size}"
        } else {
            null
        }

        val paragraphs = renderHardBreakSegments(content, data, loopContext, fontCache, face) { paragraph, index, lastIndex ->
            // Headings are bold by default, but in the *selected* family.
            paragraph.setFont(
                fontCache.font(
                    face.ref,
                    maxOf(face.baseWeight, app.epistola.generation.pdf.FontCache.BOLD_THRESHOLD),
                    face.baseItalic,
                ),
            )
            paragraph.setFontSize(fontSize)
            applyTextStyles(paragraph, resolvedStyles)
            // Hard break lines: tight spacing, only first/last get heading margins
            paragraph.setMarginTop(if (index == 0) marginVertical else 0f)
            paragraph.setMarginBottom(if (index == lastIndex) marginVertical else 0f)
            // Tag as a semantic heading for screen readers (WCAG PDF9)
            paragraph.accessibilityProperties.role = headingRole
            // Anchor the bookmark destination at the heading start (WCAG PDF2)
            if (index == 0 && destinationName != null) {
                paragraph.setDestination(destinationName)
            }
        }

        if (destinationName != null) {
            bookmarkCollector!!.add(BookmarkEntry(level, headingText, destinationName))
        }

        return paragraphs
    }

    /**
     * Split inline content at `hard_break` nodes. Each returned list is the
     * inline run for one rendered line; an empty list represents a blank line
     * (the segment is either between consecutive hard breaks or sits on the
     * start/end of a paragraph that begins/ends with a hard break).
     */
    private fun splitAtHardBreaks(
        content: kotlin.collections.List<Map<String, Any>>,
    ): kotlin.collections.List<kotlin.collections.List<Map<String, Any>>> {
        val segments = mutableListOf<kotlin.collections.List<Map<String, Any>>>()
        var current = mutableListOf<Map<String, Any>>()
        for (child in content) {
            val childType = child["type"] as? String
            if (childType == "hard_break" || childType == "hardBreak") {
                segments.add(current)
                current = mutableListOf()
            } else {
                current.add(child)
            }
        }
        segments.add(current)
        return segments
    }

    /**
     * Render a paragraph- or heading-shaped node as one iText `Paragraph` per
     * hard-break segment. The caller provides [decorate] with the per-segment
     * font / margin / style / accessibility policy (the only thing paragraphs
     * and headings actually differ on); padding, spacing-ratio and the
     * empty-segment placeholder are handled centrally so the two node types
     * can't drift.
     */
    private fun renderHardBreakSegments(
        content: kotlin.collections.List<Map<String, Any>>,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?>,
        fontCache: app.epistola.generation.pdf.FontCache,
        face: FaceContext,
        decorate: (paragraph: Paragraph, segmentIndex: Int, lastSegmentIndex: Int) -> Unit,
    ): kotlin.collections.List<Paragraph> {
        val segments = splitAtHardBreaks(content)
        val lastIndex = segments.size - 1
        return segments.mapIndexed { index, segment ->
            val paragraph = Paragraph()
            decorate(paragraph, index, lastIndex)
            paragraph.setPaddingTop(0f)
            paragraph.setPaddingBottom(0f)
            paragraph.setSpacingRatio(0f)
            if (segment.isNotEmpty()) {
                addInlineContent(paragraph, segment, data, loopContext, fontCache, face)
            } else {
                // Empty paragraph or hard-break-only segment: editor shows a blank
                // line, but a content-less iText Paragraph collapses to zero height.
                // A NBSP gives the paragraph one line of vertical space.
                paragraph.add(Text(BLANK_LINE_PLACEHOLDER))
            }
            paragraph
        }
    }

    private fun getHeadingRole(level: Int): String = when (level) {
        1 -> StandardRoles.H1
        2 -> StandardRoles.H2
        3 -> StandardRoles.H3
        4 -> StandardRoles.H4
        5 -> StandardRoles.H5
        6 -> StandardRoles.H6
        else -> StandardRoles.H1
    }

    /**
     * Flattens a heading's inline content to plain text for the document
     * outline, resolving embedded expressions the same way [addInlineContent]
     * does so the bookmark label matches the rendered heading.
     */
    private fun extractPlainText(
        content: kotlin.collections.List<Map<String, Any>>,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?>,
    ): String = buildString {
        for (child in content) {
            when (child["type"] as? String) {
                "text" -> {
                    val textContent = child["text"] as? String ?: ""
                    append(
                        if (suppliedValue) {
                            textContent
                        } else if (marking != null) {
                            ExpressionEvaluator.EMBEDDED_EXPRESSION.replace(textContent) {
                                marking.plain(marking.evaluate(expressionEvaluator, it.groupValues[1], defaultLanguage, data, loopContext))
                            }
                        } else {
                            expressionEvaluator.processTemplate(textContent, defaultLanguage, data, loopContext)
                        },
                    )
                }

                "expression" -> if (!suppliedValue) {
                    @Suppress("UNCHECKED_CAST")
                    val exprAttrs = child["attrs"] as? Map<String, Any>
                    val expressionRaw = exprAttrs?.get("expression") as? String ?: ""
                    // A JavaScript expression fails the render; it is never evaluated as JSONata.
                    UnsupportedExpressionLanguages.rejectJavaScript(exprAttrs?.get("language") as? String)
                    val language = defaultLanguage
                    if (marking != null) {
                        append(marking.plain(marking.evaluate(expressionEvaluator, expressionRaw, language, data, loopContext)))
                        continue
                    }
                    val value = expressionEvaluator.evaluate(expressionRaw, language, data, loopContext)
                    append(ExpressionEvaluator.valueToString(value))
                }
            }
        }
    }.trim()

    private fun convertBulletList(
        node: Map<String, Any>,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?>,
        fontCache: app.epistola.generation.pdf.FontCache,
        resolvedStyles: Map<String, Any>,
        face: FaceContext,
    ): List {
        @Suppress("UNCHECKED_CAST")
        val attrs = node["attrs"] as? Map<String, Any>
        val listStyle = attrs?.get("listStyle") as? String ?: "disc"

        val list = List()
        // Render the marker glyph in the *content* font, not iText's default (Helvetica).
        // The standard WinAnsi font lacks the circle (○) / square (■) bullet glyphs; the
        // selected family (e.g. Inter) carries them. When the content font also lacks the
        // glyph, fall back to a font that has it, so the marker never silently drops to
        // nothing — keeping the PDF in step with the editor, which renders these via CSS
        // list-style-type (#401).
        val marker = renderingDefaults.bulletMarker(listStyle)
        val contentFont = fontCache.font(face.ref, face.baseWeight, face.baseItalic)
        list.setListSymbol(Text(marker).setFont(fontCache.fontCoveringOrFallback(contentFont, marker)))
        list.setMarginBottom(renderingDefaults.listMarginBottom)
        list.setMarginLeft(renderingDefaults.listMarginLeft)
        alignListMarkers(list, resolvedStyles)

        @Suppress("UNCHECKED_CAST")
        val items = node["content"] as? kotlin.collections.List<Map<String, Any>> ?: emptyList()

        val validItems = items.filter { it["type"] == "listItem" || it["type"] == "list_item" }
        for ((index, item) in validItems.withIndex()) {
            val listItem = convertListItem(item, data, loopContext, fontCache, resolvedStyles, face, index, validItems.lastIndex)
            list.add(listItem)
        }

        return list
    }

    private fun convertOrderedList(
        node: Map<String, Any>,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?>,
        fontCache: app.epistola.generation.pdf.FontCache,
        resolvedStyles: Map<String, Any>,
        face: FaceContext,
    ): List {
        @Suppress("UNCHECKED_CAST")
        val attrs = node["attrs"] as? Map<String, Any>
        val listTypeStr = attrs?.get("listType") as? String ?: "decimal"
        val startNumber = (attrs?.get("order") as? Number)?.toInt() ?: 1

        val numberingType = when (listTypeStr) {
            "lower-alpha" -> ListNumberingType.ENGLISH_LOWER
            "upper-alpha" -> ListNumberingType.ENGLISH_UPPER
            "lower-roman" -> ListNumberingType.ROMAN_LOWER
            "upper-roman" -> ListNumberingType.ROMAN_UPPER
            else -> ListNumberingType.DECIMAL
        }

        val list = List(numberingType)
        if (startNumber > 1) list.setItemStartIndex(startNumber)
        list.setMarginBottom(renderingDefaults.listMarginBottom)
        list.setMarginLeft(renderingDefaults.listMarginLeft)
        alignListMarkers(list, resolvedStyles)

        @Suppress("UNCHECKED_CAST")
        val items = node["content"] as? kotlin.collections.List<Map<String, Any>> ?: emptyList()

        val validItems = items.filter { it["type"] == "listItem" || it["type"] == "list_item" }
        for ((index, item) in validItems.withIndex()) {
            val listItem = convertListItem(item, data, loopContext, fontCache, resolvedStyles, face, index, validItems.lastIndex)
            list.add(listItem)
        }

        return list
    }

    /**
     * Line [list]'s markers up as the editor shows them (#1509), whatever the rendering defaults
     * version: markers that did not line up were a bug, so every release gets the fix.
     *
     * In centred or right-aligned text the marker goes inside the line, so it moves with the text,
     * and the list loses its left margin, which would push the centre off. Otherwise its markers
     * fill a column of [RenderingDefaults.listMarkerColumn], so every list's text starts at the same
     * place ([MarkerColumnListRenderer]).
     */
    private fun alignListMarkers(list: List, resolvedStyles: Map<String, Any>) {
        val align = (resolvedStyles["textAlign"] as? String)?.lowercase()
        if (align == "center" || align == "right") {
            list.setProperty(Property.LIST_SYMBOL_POSITION, ListSymbolPosition.INSIDE)
            list.setMarginLeft(0f)
        } else {
            list.setNextRenderer(MarkerColumnListRenderer(list, renderingDefaults.listMarkerColumn))
        }
    }

    private fun convertListItem(
        item: Map<String, Any>,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?>,
        fontCache: app.epistola.generation.pdf.FontCache,
        resolvedStyles: Map<String, Any>,
        face: FaceContext,
        itemIndex: Int,
        lastItemIndex: Int,
    ): ListItem {
        val listItem = ListItem()
        val spacing = (resolvedStyles["listItemSpacing"] as? Number)?.toFloat()
            ?: renderingDefaults.listItemMarginBottom
        listItem.setMarginBottom(
            if (!renderingDefaults.listItemSpacingBetweenOnly || itemIndex < lastItemIndex) spacing else 0f,
        )

        @Suppress("UNCHECKED_CAST")
        val content = item["content"] as? kotlin.collections.List<Map<String, Any>> ?: emptyList()

        // A list item holds paragraphs and, for nested lists ("opsomming in een
        // opsomming"), child bullet/ordered lists. Recurse so arbitrary nesting
        // depth renders — matching what the editor shows.
        for (child in content) {
            when (child["type"]) {
                "paragraph" -> {
                    @Suppress("UNCHECKED_CAST")
                    val paragraphContent = child["content"] as? kotlin.collections.List<Map<String, Any>>
                    if (paragraphContent != null) {
                        val paragraph = Paragraph()
                        applyTextStyles(paragraph, resolvedStyles)
                        paragraph.setMarginTop(0f)
                        paragraph.setMarginBottom(0f)
                        addInlineContent(paragraph, paragraphContent, data, loopContext, fontCache, face)
                        listItem.add(paragraph)
                    }
                }

                "bulletList", "bullet_list" -> listItem.add(convertBulletList(child, data, loopContext, fontCache, resolvedStyles, face))

                "orderedList", "ordered_list" -> listItem.add(convertOrderedList(child, data, loopContext, fontCache, resolvedStyles, face))
            }
        }

        return listItem
    }

    private fun addInlineContent(
        paragraph: Paragraph,
        content: kotlin.collections.List<Map<String, Any>>,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?>,
        fontCache: app.epistola.generation.pdf.FontCache,
        face: FaceContext,
    ) {
        for (child in content) {
            val type = child["type"] as? String ?: continue

            when (type) {
                // A standard text's values are filled in before a document is drawn (ADR 0059); one that
                // reaches here would be left out unseen.
                VALUE, BLANK -> throw UnfilledStandardTextException()

                "text" -> {
                    val textContent = child["text"] as? String ?: ""

                    @Suppress("UNCHECKED_CAST")
                    val marks = child["marks"] as? kotlin.collections.List<Map<String, Any>>
                    val asText = { value: String -> formattedText(renderable(value), marks, fontCache, face) }
                    // Template text evaluates `{{…}}` in it with the default language; a supplied value
                    // is printed as written, and in a marked preview shown as the data it is.
                    if (suppliedValue) {
                        paragraph.add(if (marking != null && shown != null) marking.used(asText(textContent), shown) else asText(textContent))
                    } else if (marking != null) {
                        markedTexts(marking, textContent, data, loopContext, asText).forEach(paragraph::add)
                    } else {
                        // Process any embedded expressions in the text using the default language
                        paragraph.add(asText(expressionEvaluator.processTemplate(textContent, defaultLanguage, data, loopContext)))
                    }
                }

                "hard_break", "hardBreak" -> {
                    // Hard breaks are handled by splitting paragraphs in convertParagraph/convertHeading.
                    // This case should not be reached, but is kept as a safe fallback.
                }

                "expression" -> if (suppliedValue) {
                    log.debug("Leaving out an expression node in supplied rich text")
                } else {
                    // Expression atom node
                    @Suppress("UNCHECKED_CAST")
                    val attrs = child["attrs"] as? Map<String, Any>
                    val expressionRaw = attrs?.get("expression") as? String ?: ""
                    // Inline expressions use the converter's default language. A JavaScript
                    // expression fails the render; it is never evaluated as JSONata.
                    UnsupportedExpressionLanguages.rejectJavaScript(attrs?.get("language") as? String)
                    val language = defaultLanguage
                    if (marking != null) {
                        addMarkedExpression(paragraph, marking, marking.evaluate(expressionEvaluator, expressionRaw, language, data, loopContext), fontCache, face)
                        continue
                    }
                    val value = expressionEvaluator.evaluate(
                        expressionRaw,
                        language,
                        data,
                        loopContext,
                    )
                    if (isRichTextDoc(value)) {
                        addRichTextInline(paragraph, value, fontCache, face)
                    } else {
                        paragraph.add(Text(renderable(ExpressionEvaluator.valueToString(value))))
                    }
                }
            }
        }
    }

    /**
     * Returns true when the resolved value matches the rich-text doc shape
     * (`{ "type": "doc", "content": [...] }`) so we can inline its content
     * instead of falling back to `valueToString`.
     */
    @Suppress("UNCHECKED_CAST")
    private fun isRichTextDoc(value: Any?): Boolean {
        val map = value as? Map<String, Any?> ?: return false
        if (map["type"] != "doc") return false
        return map["content"] is kotlin.collections.List<*>
    }

    /**
     * Inline the inline content of a rich-text doc into the surrounding paragraph.
     *
     * Phase 1: only paragraph-level inline content (text + marks, hard breaks)
     * is rendered; block-level content (lists, multiple paragraphs) is dropped
     * here and a debug log records the skipped node types — block content
     * belongs in the `richTextVariable` component, not in an inline expression
     * chip. The `expressionEvaluator.processTemplate` call is intentionally
     * skipped because phase-1 rich-text values may not contain expressions.
     */
    @Suppress("UNCHECKED_CAST")
    private fun addRichTextInline(
        paragraph: Paragraph,
        doc: Any?,
        fontCache: app.epistola.generation.pdf.FontCache,
        face: FaceContext,
        source: Traced? = null,
    ) {
        val docMap = doc as? Map<String, Any?> ?: return
        val blocks = docMap["content"] as? kotlin.collections.List<Map<String, Any>> ?: return
        for (block in blocks) {
            val blockType = block["type"] as? String
            if (blockType != "paragraph") {
                log.debug("Dropping block-level rich-text node from inline context nodeType={}", blockType)
                continue
            }
            val inline = block["content"] as? kotlin.collections.List<Map<String, Any>> ?: continue
            for (child in inline) {
                when (child["type"] as? String) {
                    "text" -> {
                        val textContent = renderable(child["text"] as? String ?: "")
                        val marks = child["marks"] as? kotlin.collections.List<Map<String, Any>>
                        val text = formattedText(textContent, marks, fontCache, face)
                        paragraph.add(if (marking != null && source != null) marking.used(text, source) else text)
                    }

                    "hard_break", "hardBreak" -> {
                        // Soft fall-through inside an inline binding: a literal newline
                        // would split the host paragraph, which we cannot do here.
                        paragraph.add(Text(" "))
                    }
                }
            }
        }
    }

    /** [content] with its [marks]: a link element when one of them is a link, plain text otherwise. */
    private fun formattedText(
        content: String,
        marks: kotlin.collections.List<Map<String, Any>>?,
        fontCache: app.epistola.generation.pdf.FontCache,
        face: FaceContext,
    ): Text {
        val linkHref = marks?.findLinkHref()
        val text: Text = if (linkHref != null) {
            val link = Link(content, PdfAction.createURI(linkHref))
                .setUnderline()
                .setFontColor(LINK_COLOR)
            // Accessible description for the link (WCAG PDF13)
            link.accessibilityProperties.setAlternateDescription(content)
            link
        } else {
            Text(content)
        }
        if (marks != null) applyMarks(text, marks, fontCache, face)
        return text
    }

    /** The text pieces of [template] in a marked render: its fixed text as it is, each value with its marking. */
    private fun markedTexts(
        marking: RenderMarking,
        template: String,
        data: Map<String, Any?>,
        loopContext: Map<String, Any?>,
        asText: (String) -> Text,
    ): kotlin.collections.List<Text> = buildList {
        fun fixed(text: String) {
            if (text.isNotEmpty()) add(if (shown != null) marking.used(asText(text), shown) else asText(text))
        }
        var end = 0
        for (match in ExpressionEvaluator.EMBEDDED_EXPRESSION.findAll(template)) {
            fixed(template.substring(end, match.range.first))
            addAll(marking.inline(marking.evaluate(expressionEvaluator, match.groupValues[1], defaultLanguage, data, loopContext), asText))
            end = match.range.last + 1
        }
        fixed(template.substring(end))
        if (isEmpty()) add(asText(""))
    }

    private fun addMarkedExpression(
        paragraph: Paragraph,
        marking: RenderMarking,
        outcome: Traced,
        fontCache: app.epistola.generation.pdf.FontCache,
        face: FaceContext,
    ) {
        if (isRichTextDoc(outcome.shown)) {
            val whole = marking.tracer.whole(outcome)
            if (whole.missing.isEmpty() && whole.invalid.isEmpty()) {
                addRichTextInline(paragraph, whole.shown, fontCache, face, whole)
                return
            }
        }
        marking.inline(outcome) { Text(renderable(it)) }.forEach(paragraph::add)
    }

    private fun applyMarks(text: Text, marks: kotlin.collections.List<Map<String, Any>>, fontCache: app.epistola.generation.pdf.FontCache, face: FaceContext) {
        var isBold = false
        var isItalic = false

        for (mark in marks) {
            when (mark["type"]) {
                "bold", "strong" -> isBold = true

                "italic", "em" -> isItalic = true

                "underline" -> text.setUnderline()

                "strike", "strikethrough" -> text.setLineThrough()

                "subscript" -> {
                    text.setTextRise(-3f)
                    text.setFontSize(renderingDefaults.baseFontSizePt * 0.75f)
                }

                "superscript" -> {
                    text.setTextRise(5f)
                    text.setFontSize(renderingDefaults.baseFontSizePt * 0.75f)
                }

                "link" -> { /* handled separately via Link element */ }

                "textStyle" -> {
                    @Suppress("UNCHECKED_CAST")
                    val attrs = mark["attrs"] as? Map<String, Any>
                    attrs?.get("color")?.let { color ->
                        if (color is String && color.startsWith("#")) {
                            val deviceRgb = parseHexColor(color)
                            if (deviceRgb != null) {
                                text.setFontColor(deviceRgb)
                            }
                        }
                    }
                }
            }
        }

        // A bold/italic mark changes the face relative to the surrounding
        // text's base. Resolve through the *selected* family (via FontCache;
        // a null family falls back to the built-in by weight/italic). When no
        // weight/italic-affecting mark is present, leave the font unset so the
        // run inherits the container's already-resolved family face.
        if (isBold || isItalic) {
            val effectiveWeight = if (isBold) {
                maxOf(face.baseWeight, app.epistola.generation.pdf.FontCache.BOLD_THRESHOLD)
            } else {
                face.baseWeight
            }
            val effectiveItalic = face.baseItalic || isItalic
            text.setFont(fontCache.font(face.ref, effectiveWeight, effectiveItalic))
        }
    }

    companion object {
        private val log = org.slf4j.LoggerFactory.getLogger(ProseMirrorConverter::class.java)

        /** A standard text's value, and a blank it leaves, in a letter's data (`richtext-block-v2`). */
        private const val VALUE = "value"
        private const val BLANK = "blank"

        /** Standard link color (blue) used for hyperlinks in PDF output. */
        private val LINK_COLOR = DeviceRgb(0, 0, 238)

        /** Non-breaking space used to give an empty paragraph one line of height. */
        private const val BLANK_LINE_PLACEHOLDER = " "

        /** Extracts the href from a link mark, if present. */
        private fun kotlin.collections.List<Map<String, Any>>.findLinkHref(): String? {
            val linkMark = firstOrNull { it["type"] == "link" } ?: return null

            @Suppress("UNCHECKED_CAST")
            val attrs = linkMark["attrs"] as? Map<String, Any> ?: return null
            val href = attrs["href"] as? String
            return href?.takeIf { it.isNotBlank() }
        }
    }

    /**
     * Apply pre-resolved text styles (lineHeight, etc.) to a paragraph.
     * This is the single place to add new style properties that affect ProseMirror paragraphs/headings.
     * Values in the map should already be in points (resolved by the caller).
     */
    private fun applyTextStyles(paragraph: Paragraph, resolvedStyles: Map<String, Any>) {
        (resolvedStyles["lineHeight"] as? Float)?.let {
            if (renderingDefaults.cssLineHeight) {
                app.epistola.generation.pdf.CssLineHeight.apply(paragraph, it)
            } else {
                paragraph.setMultipliedLeading(it)
            }
        }
    }

    private fun parseHexColor(hex: String): DeviceRgb? = try {
        val cleanHex = hex.removePrefix("#")
        when (cleanHex.length) {
            6 -> {
                val r = cleanHex.substring(0, 2).toInt(16)
                val g = cleanHex.substring(2, 4).toInt(16)
                val b = cleanHex.substring(4, 6).toInt(16)
                DeviceRgb(r, g, b)
            }

            3 -> {
                val r = cleanHex.substring(0, 1).repeat(2).toInt(16)
                val g = cleanHex.substring(1, 2).repeat(2).toInt(16)
                val b = cleanHex.substring(2, 3).repeat(2).toInt(16)
                DeviceRgb(r, g, b)
            }

            else -> null
        }
    } catch (_: Exception) {
        null
    }
}

/**
 * Rich text holds a standard text, or a mark for one of its placeholders, that was not filled in. A
 * text is filled in from the letter's data before a document is drawn (ADR 0059); drawing it as it is
 * would leave the text out without anyone seeing.
 */
class UnfilledStandardTextException : IllegalStateException("Rich text names a standard text that was not filled in before the document was drawn")
