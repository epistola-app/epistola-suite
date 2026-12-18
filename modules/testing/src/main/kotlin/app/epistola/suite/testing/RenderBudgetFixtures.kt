// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.mediator.Mediator
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.model.Node
import app.epistola.suite.templates.model.Slot
import app.epistola.suite.templates.model.TemplateDocument
import app.epistola.template.model.ThemeRef

/**
 * A template that renders one line per entry of the data's `items`, so the data decides how large the
 * document is: what the render budget is for (EPIS-2026-009).
 */
val LINE_PER_ITEM = TemplateDocument(
    modelVersion = 1,
    root = "root",
    nodes = mapOf(
        "root" to Node(id = "root", type = "root", slots = listOf("root-slot")),
        "lines" to Node(id = "lines", type = "loop", slots = listOf("lines-slot"), props = mapOf("expression" to mapOf("raw" to "items", "language" to "simple_path"), "itemAlias" to "item")),
        "line" to Node(
            id = "line",
            type = "text",
            props = mapOf("content" to mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Line {{item}}")))))),
        ),
    ),
    slots = mapOf(
        "root-slot" to Slot(id = "root-slot", nodeId = "root", name = "children", children = listOf("lines")),
        "lines-slot" to Slot(id = "lines-slot", nodeId = "lines", name = "body", children = listOf("line")),
    ),
    themeRef = ThemeRef.Inherit,
)

/** The data for [LINE_PER_ITEM] as JSON, with more items than the default budget lets one render have. */
fun itemsOverRenderBudget(): String = (1..20_001).joinToString(",", """{"items": [""", "]}")

/** Releases template [templateKey] in [tenantKey]'s default catalog, with [LINE_PER_ITEM] as its content. Call inside `withMediator`. */
fun Mediator.releaseLinePerItemTemplate(tenantKey: TenantKey, templateKey: TemplateKey) {
    val templateId = TemplateId(templateKey, CatalogId.default(TenantId(tenantKey)))
    CreateDocumentTemplate(id = templateId, name = "Lines", catalogVersion = null).execute()
    val variantId = VariantId(VariantKey.INITIAL, templateId)
    UpdateVariantContent(variantId = variantId, templateModel = LINE_PER_ITEM, catalogVersion = null).execute()
    publishAndRelease(variantId)
}
