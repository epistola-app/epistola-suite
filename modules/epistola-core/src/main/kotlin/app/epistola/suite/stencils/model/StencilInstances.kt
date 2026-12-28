// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.stencils.model

import app.epistola.catalog.validation.TemplateValidationLimits
import app.epistola.suite.stencils.PlaceholderNodeKeys
import app.epistola.suite.stencils.StencilNodeKeys
import app.epistola.suite.templates.model.Node
import app.epistola.suite.templates.model.NodeParameterKeys
import app.epistola.suite.templates.model.Slot
import app.epistola.suite.templates.model.TemplateDocument

/**
 * A stencil instance as a template stores it, and as the editor and the renderer see it.
 *
 * A template stores an instance **by reference**: the stencil node names the stencil (key, and
 * catalog when it is not the template's own) and holds what the template supplies — its parameter
 * bindings, and in its `children` slot one placeholder node per placeholder it fills, carrying the
 * fill. The stencil's own content is not stored in the template, so a change to the stencil reaches
 * every template that uses it with nothing to update.
 *
 * - [collapse] turns instances with the stencil's content inlined (what the editor edits) back into
 *   the stored form.
 * - [expand] inlines each stencil's content for the editor and the renderer, puts each fill into
 *   its placeholder by name, and reports where the document no longer fits a stencil it uses.
 *
 * Stencils may contain stencil instances. [expand] inlines them too: a reference without a catalog
 * means the catalog of the stencil it sits in, a stencil reaching itself is a [Problem.RECURSION],
 * and nesting stops at [TemplateValidationLimits.MAX_STENCIL_NESTING_DEPTH].
 *
 * Expanded node and slot IDs are derived from the instance and the stencil's own IDs, so expanding
 * the same document twice gives the same IDs; fill content keeps the IDs the template gave it.
 */
object StencilInstances {
    /** Reads a contract's fields as the plain maps [BindingTypes] walks. */
    private val FIELDS_READER = tools.jackson.databind.json.JsonMapper.builder().build()

    /** A stencil's content and parameter schema, as an instance resolves it. */
    data class Content(
        val document: TemplateDocument,
        val parameterSchema: Map<String, Any?>?,
        /** The stencil reads the template's data (ADR 0006 part 5). */
        val readsTemplateData: Boolean = false,
        /**
         * The catalog the stencil is of, as the resolver names catalogs: what the stencil's own
         * instances resolve from. Null for the catalog it was asked from.
         */
        val catalog: String? = null,
        /**
         * What the resolver is asked from for the stencil's own instances, when the catalog alone does
         * not say it: two releases of a catalog can both be used, and pin different releases of a third.
         */
        val origin: String? = catalog,
    )

    /**
     * Resolves the stencil [stencilKey] that an instance in content of catalog [from] names by
     * [alias] (null for [from] itself), or null when there is none. Catalogs are named as the caller
     * chooses (an address, `namespace/key`, in the suite): a reference resolves from the catalog of
     * the content it is written in (ADR 0034, section 9), so a stencil's own instances resolve from
     * the stencil's catalog, or its [Content.origin] when it has one.
     */
    fun interface Resolver {
        fun resolve(stencilKey: String, alias: String?, from: String): Content?
    }

    enum class Problem {
        /** No stencil with that key in the catalog the instance names. */
        STENCIL_NOT_FOUND,

        /** The stencil contains, directly or further down, an instance of itself. */
        RECURSION,

        /** Stencils are nested deeper than [TemplateValidationLimits.MAX_STENCIL_NESTING_DEPTH]. */
        DEPTH_EXCEEDED,

        /** The document fills a placeholder the stencil does not have. */
        UNKNOWN_PLACEHOLDER,

        /** The stencil requires a parameter the document neither binds nor gets a default for. */
        UNBOUND_REQUIRED_PARAMETER,

        /** The document binds a parameter the stencil does not declare. */
        UNKNOWN_PARAMETER,

        /**
         * The document binds a parameter the stencil no longer declares ([Finding.detail]) and leaves
         * one it declares unbound ([Finding.name]): most likely the parameter was renamed, and the
         * instance would render without it.
         */
        PROBABLY_RENAMED_PARAMETER,

        /**
         * The document binds a value whose type is certain (a literal, or a field the template's data
         * contract types) to a parameter declared with another type. [Finding.detail] says which.
         */
        PARAMETER_TYPE_MISMATCH,
    }

    /**
     * Where a document no longer fits a stencil it uses. [usedIn] names the stencil whose content
     * holds the instance, or is null for an instance in the document itself; [name] is the
     * placeholder or parameter.
     */
    data class Finding(
        val instanceNodeId: String,
        val stencilKey: String,
        val catalogKey: String,
        val usedIn: StencilRef?,
        val problem: Problem,
        val name: String? = null,
        /** What else the problem names: the old binding of a rename, the types of a mismatch. */
        val detail: String? = null,
    ) {
        /** Only an unknown binding is harmless: it is ignored when rendering. */
        val blocking: Boolean get() = problem != Problem.UNKNOWN_PARAMETER
    }

    data class StencilRef(val stencilKey: String, val catalogKey: String)

    data class Expanded(
        val document: TemplateDocument,
        val findings: List<Finding>,
    )

    /** Props an instance carries only while expanded, or carried as a version pin before 2.0. */
    private val TRANSIENT_PROPS = setOf(
        StencilNodeKeys.PROP_VERSION,
        StencilNodeKeys.PROP_DRAFT_VERSION,
        StencilNodeKeys.PROP_PARAMETER_SCHEMA_SNAPSHOT,
        StencilNodeKeys.PROP_READS_TEMPLATE_DATA,
    )

    /**
     * The stored form of [document]: every stencil instance reachable from the root keeps only its
     * reference, its bindings and its non-empty fills; instances inside a fill are collapsed too.
     * Idempotent.
     */
    fun collapse(document: TemplateDocument): TemplateDocument {
        if (document.nodes.values.none { it.type == StencilNodeKeys.NODE_TYPE }) return document
        val nodes = document.nodes.toMutableMap()
        val slots = document.slots.toMutableMap()

        fun walk(nodeId: String) {
            val node = nodes[nodeId] ?: return
            if (node.type != StencilNodeKeys.NODE_TYPE) {
                node.slots.mapNotNull(slots::get).forEach { slot -> slot.children.forEach(::walk) }
                return
            }
            val fills = collapseInstance(node, nodes, slots)
            // Template content inside a fill may hold instances of its own.
            fills.forEach { fill -> fill.children.forEach(::walk) }
        }
        walk(document.root)
        return document.copy(nodes = nodes, slots = slots)
    }

    private fun collapseInstance(instance: Node, nodes: MutableMap<String, Node>, slots: MutableMap<String, Slot>): Collection<Fill> {
        val childrenSlot = instance.slots.mapNotNull(slots::get).firstOrNull { it.name == StencilNodeKeys.SLOT_CHILDREN }
        val fills = childrenSlot?.let { fillsByName(it.children, nodes, slots) }.orEmpty().toSortedMap()

        // Drop the inlined content, keeping each fill's subtree as it is.
        val keep = fills.values.flatMap { it.children }.toSet()
        childrenSlot?.children?.forEach { removeSubtree(it, nodes, slots, keep) }
        instance.slots.filter { it != childrenSlot?.id }.forEach { slotId ->
            slots.remove(slotId)?.children?.forEach { removeSubtree(it, nodes, slots, keep) }
        }

        // The stored placeholder nodes get IDs from the instance and the name, so the stored form is
        // the same however it was reached — editing and saving an unchanged template changes nothing.
        val placeholderIds = fills.map { (name, fill) ->
            val placeholderId = "${instance.id}:fill:$name"
            val fillSlotId = "$placeholderId:${PlaceholderNodeKeys.SLOT_FILL}"
            nodes[placeholderId] = Node(
                id = placeholderId,
                type = PlaceholderNodeKeys.NODE_TYPE,
                slots = listOf(fillSlotId),
                props = mapOf(PlaceholderNodeKeys.PROP_NAME to name) +
                    listOfNotNull(fill.parametersAs?.let { PlaceholderNodeKeys.PROP_PARAMETERS_AS to it }),
            )
            slots[fillSlotId] = Slot(id = fillSlotId, nodeId = placeholderId, name = PlaceholderNodeKeys.SLOT_FILL, children = fill.children)
            placeholderId
        }
        val childrenSlotId = "${instance.id}:${StencilNodeKeys.SLOT_CHILDREN}"
        childrenSlot?.let { slots.remove(it.id) }
        slots[childrenSlotId] = Slot(id = childrenSlotId, nodeId = instance.id, name = StencilNodeKeys.SLOT_CHILDREN, children = placeholderIds)
        nodes[instance.id] = instance.copy(
            slots = listOf(childrenSlotId),
            props = instance.props.orEmpty().filterKeys { it !in TRANSIENT_PROPS }.ifEmpty { null },
        )
        return fills.values
    }

    /**
     * [document], owned by catalog [catalogKey], with every stencil instance's content inlined from
     * [resolver], and every way it no longer fits the stencils it uses. An instance whose stencil
     * cannot be inlined keeps its fills and renders nothing of the stencil. With the template's
     * data contract's fields, a binding of an instance written in the template whose type is certain
     * is checked against the parameter's ([BindingTypes]).
     */
    fun expand(document: TemplateDocument, catalogKey: String, resolver: Resolver): Expanded = expand(document, catalogKey, resolver, null)

    /** [expand], judging the bindings written in the template by the template's contract's [fields] too. */
    fun expand(document: TemplateDocument, catalogKey: String, resolver: Resolver, fields: app.epistola.suite.templates.validation.FieldView?): Expanded {
        @Suppress("UNCHECKED_CAST")
        val dataModel = fields?.let { FIELDS_READER.convertValue(it.node, Map::class.java) as Map<String, Any?> }
        val stored = collapse(document)
        if (stored.nodes.values.none { it.type == StencilNodeKeys.NODE_TYPE }) return Expanded(stored, emptyList())
        val nodes = stored.nodes.toMutableMap()
        val slots = stored.slots.toMutableMap()
        val findings = mutableListOf<Finding>()
        // A fill is expanded in its own context before it moves into the inlined stencil; walking the
        // stencil afterwards reaches it again and must leave it alone.
        val expanded = mutableSetOf<String>()

        /** Expands the instances below [nodeId]; [path] is the stencils already being inlined. */
        fun walk(nodeId: String, contextCatalog: String, origin: String, path: List<StencilRef>, inLoop: Boolean = false) {
            val node = nodes[nodeId] ?: return
            if (node.type != StencilNodeKeys.NODE_TYPE) {
                // Inside a loop a binding may read its item, which the data contract does not type.
                val loops = inLoop || node.type in BindingTypes.LOOP_NODE_TYPES
                node.slots.mapNotNull(slots::get).forEach { slot -> slot.children.forEach { walk(it, contextCatalog, origin, path, loops) } }
                return
            }
            if (!expanded.add(node.id)) return
            val props = node.props.orEmpty()
            val stencilKey = props[StencilNodeKeys.PROP_STENCIL_KEY] as? String ?: return
            val alias = (props[StencilNodeKeys.PROP_CATALOG_KEY] as? String)?.takeIf { it.isNotBlank() }
            val resolved = resolver.resolve(stencilKey, alias, origin)
            val ref = StencilRef(stencilKey, resolved?.catalog ?: alias ?: contextCatalog)
            fun finding(problem: Problem, name: String? = null, detail: String? = null) = Finding(node.id, ref.stencilKey, alias ?: contextCatalog, path.lastOrNull(), problem, name, detail)

            val childrenSlotId = node.slots.single()
            val fills = fillsByName(slots.getValue(childrenSlotId).children, nodes, slots)
            // Fills are the document's content, in the context it is in: expand instances there first.
            fills.values.forEach { fill -> fill.children.forEach { walk(it, contextCatalog, origin, path, inLoop) } }

            val content = when {
                ref in path -> null.also { findings += finding(Problem.RECURSION) }
                path.size >= TemplateValidationLimits.MAX_STENCIL_NESTING_DEPTH -> null.also { findings += finding(Problem.DEPTH_EXCEEDED) }
                else -> resolved ?: null.also { findings += finding(Problem.STENCIL_NOT_FOUND) }
            } ?: return

            // In its stored form, as a template's own instances are: one saved without a children slot gets it.
            val inlined = inline(node.id, collapse(content.document))
            slots.getValue(childrenSlotId).children.forEach { placeholderId -> nodes.remove(placeholderId)?.slots?.forEach(slots::remove) }
            nodes.putAll(inlined.nodes)
            slots.putAll(inlined.slots)
            slots[childrenSlotId] = slots.getValue(childrenSlotId).copy(children = inlined.rootChildren)

            // Each fill goes into the outermost placeholder of its name; inner stencils' placeholders
            // are the outer stencil's to fill, not the document's.
            val placeholders = topLevelPlaceholders(inlined.rootChildren, nodes, slots)
            placeholders.forEach { (name, placeholder) ->
                val fill = fills[name] ?: return@forEach
                val fillSlot = placeholder.slots.mapNotNull(slots::get).firstOrNull { it.name == PlaceholderNodeKeys.SLOT_FILL } ?: return@forEach
                fillSlot.children.forEach { removeSubtree(it, nodes, slots, emptySet()) }
                slots[fillSlot.id] = fillSlot.copy(children = fill.children)
                fill.parametersAs?.let { usingName ->
                    nodes[placeholder.id] = placeholder.copy(props = placeholder.props.orEmpty() + (PlaceholderNodeKeys.PROP_FILL_PARAMETERS_AS to usingName))
                }
            }
            (fills.keys - placeholders.keys).sorted().forEach { name ->
                findings += finding(Problem.UNKNOWN_PLACEHOLDER, name)
                // An unknown fill is not rendered.
                fills.getValue(name).children.forEach { removeSubtree(it, nodes, slots, emptySet()) }
            }
            // Written in the template, outside a loop: its bindings read the template's data.
            val typedData = dataModel.takeIf { path.isEmpty() && !inLoop }
            findings += parameterFindings(props, content.parameterSchema, typedData, ::finding)
            val expandedProps = props +
                listOfNotNull(
                    content.parameterSchema?.let { StencilNodeKeys.PROP_PARAMETER_SCHEMA_SNAPSHOT to it },
                    (StencilNodeKeys.PROP_READS_TEMPLATE_DATA to true).takeIf { content.readsTemplateData },
                )
            nodes[node.id] = node.copy(props = expandedProps)

            // The stencil's own instances resolve in the stencil's catalog, and are its to fit.
            inlined.rootChildren.forEach { walk(it, ref.catalogKey, content.origin ?: ref.catalogKey, path + ref) }
        }
        walk(stored.root, catalogKey, catalogKey, emptyList())
        return Expanded(stored.copy(nodes = nodes, slots = slots), findings)
    }

    private fun parameterFindings(
        props: Map<String, Any?>,
        schema: Map<String, Any?>?,
        dataModel: Map<String, Any?>?,
        finding: (Problem, String?, String?) -> Finding,
    ): List<Finding> {
        val expressions = (props[NodeParameterKeys.PROP_PARAMETER_BINDINGS] as? Map<*, *>).orEmpty()
            .mapNotNull { (name, expression) -> (name as? String)?.let { it to (expression as? String).orEmpty() } }
            .toMap()
        val bindings = expressions.keys
        val properties = (schema?.get("properties") as? Map<*, *>).orEmpty()
        val declared = properties.keys.filterIsInstance<String>().toSet()
        val required = mustBind(schema)
        val unbound = (required - bindings).sorted().map { finding(Problem.UNBOUND_REQUIRED_PARAMETER, it, null) }
        val unknownNames = (bindings - declared).sorted()
        val unknown = unknownNames.map { finding(Problem.UNKNOWN_PARAMETER, it, null) }
        // A binding the stencil lost next to a parameter it declares and nobody binds: a rename. A
        // required one is reported unbound already.
        val renamed = if (unknownNames.isEmpty()) {
            emptyList()
        } else {
            (declared - bindings - required).sorted().map { finding(Problem.PROBABLY_RENAMED_PARAMETER, it, unknownNames.joinToString(", ")) }
        }
        val mismatched = if (dataModel == null) {
            emptyList()
        } else {
            expressions.filterKeys { it in declared }.toSortedMap().mapNotNull { (name, expression) ->
                val found = BindingTypes.infer(expression, dataModel) ?: return@mapNotNull null
                val wanted = BindingTypes.declared(properties[name]) ?: return@mapNotNull null
                if (BindingTypes.fits(found, wanted)) null else finding(Problem.PARAMETER_TYPE_MISMATCH, name, "binds ${found.label}, declared ${wanted.label}")
            }
        }
        return unbound + renamed + mismatched + unknown
    }

    /**
     * The placeholders a stencil's [content] offers an instance to fill, by name: a fill for any other
     * is a [Problem.UNKNOWN_PLACEHOLDER]. What a change to a stencil is judged by, with [mustBind].
     */
    fun placeholders(content: TemplateDocument): Set<String> {
        val rootChildren = content.nodes[content.root]?.slots.orEmpty().flatMap { content.slots[it]?.children.orEmpty() }
        return topLevelPlaceholders(rootChildren, content.nodes, content.slots).keys
    }

    /**
     * The parameters of [schema] an instance must bind: required and without a default. An instance
     * that leaves one unbound is an [Problem.UNBOUND_REQUIRED_PARAMETER]; binding one the stencil does
     * not declare is harmless.
     */
    fun mustBind(schema: Map<String, Any?>?): Set<String> {
        val properties = schema?.get("properties") as? Map<*, *> ?: emptyMap<String, Any?>()
        val required = (schema?.get("required") as? List<*>)?.filterIsInstance<String>().orEmpty()
        return required.filter { (properties[it] as? Map<*, *>)?.containsKey("default") != true }.toSet()
    }

    /** A fill: the top-level nodes of a placeholder's `fill` slot, and the name the fill gives passed parameters. */
    private data class Fill(val children: List<String>, val parametersAs: String?)

    /** Non-empty fills of the outermost placeholders under [roots], by name; the first of a name wins. */
    private fun fillsByName(roots: List<String>, nodes: Map<String, Node>, slots: Map<String, Slot>): Map<String, Fill> = topLevelPlaceholders(roots, nodes, slots)
        .mapNotNull { (name, node) ->
            val fillSlot = node.slots.mapNotNull(slots::get).firstOrNull { it.name == PlaceholderNodeKeys.SLOT_FILL }
            fillSlot?.takeIf { it.children.isNotEmpty() }?.let { name to Fill(it.children, usingSideName(node, slots)) }
        }
        .toMap()

    /**
     * The name the using document gave passed parameters: carried as `fillParametersAs` while expanded,
     * stored as `parametersAs` on a fill (which has no `default` slot — on a stencil's own placeholder,
     * `parametersAs` is the author's default, not the using side's choice).
     */
    private fun usingSideName(placeholder: Node, slots: Map<String, Slot>): String? {
        val props = placeholder.props.orEmpty()
        (props[PlaceholderNodeKeys.PROP_FILL_PARAMETERS_AS] as? String)?.let { return it }
        val isStoredFill = placeholder.slots.mapNotNull(slots::get).none { it.name == PlaceholderNodeKeys.SLOT_DEFAULT }
        return (props[PlaceholderNodeKeys.PROP_PARAMETERS_AS] as? String).takeIf { isStoredFill }
    }

    /**
     * The placeholders under [roots] that belong to this level, by name (first wins): not inside
     * another placeholder. A nested stencil instance's own placeholders are its stencil's, but the
     * fills the instance carries are this level's content, so they are searched.
     */
    private fun topLevelPlaceholders(roots: List<String>, nodes: Map<String, Node>, slots: Map<String, Slot>): Map<String, Node> {
        val result = linkedMapOf<String, Node>()
        fun fillSlotsOf(placeholder: Node) = placeholder.slots.mapNotNull(slots::get).filter { it.name == PlaceholderNodeKeys.SLOT_FILL }
        fun visit(nodeId: String) {
            val node = nodes[nodeId] ?: return
            when (node.type) {
                PlaceholderNodeKeys.NODE_TYPE -> (node.props?.get(PlaceholderNodeKeys.PROP_NAME) as? String)?.let { result.putIfAbsent(it, node) }

                StencilNodeKeys.NODE_TYPE -> node.slots.mapNotNull(slots::get).flatMap { it.children }.mapNotNull(nodes::get)
                    .forEach { carrier -> fillSlotsOf(carrier).flatMap { it.children }.forEach(::visit) }

                else -> node.slots.mapNotNull(slots::get).forEach { slot -> slot.children.forEach(::visit) }
            }
        }
        roots.forEach(::visit)
        return result
    }

    private class Inlined(val rootChildren: List<String>, val nodes: Map<String, Node>, val slots: Map<String, Slot>)

    /** The stencil's content below its root, re-keyed under [instanceId]. */
    private fun inline(instanceId: String, content: TemplateDocument): Inlined {
        fun nodeId(id: String) = "$instanceId:$id"
        fun slotId(id: String) = "$instanceId:s:$id"
        val rootSlots = content.nodes[content.root]?.slots.orEmpty().toSet()
        val nodes = content.nodes.values
            .filter { it.id != content.root }
            .associate { nodeId(it.id) to it.copy(id = nodeId(it.id), slots = it.slots.map(::slotId)) }
        val slots = content.slots.values
            .filter { it.id !in rootSlots }
            .associate { slotId(it.id) to it.copy(id = slotId(it.id), nodeId = nodeId(it.nodeId), children = it.children.map(::nodeId)) }
        val rootChildren = rootSlots.flatMap { content.slots[it]?.children.orEmpty() }.map(::nodeId)
        return Inlined(rootChildren, nodes, slots)
    }

    private fun removeSubtree(id: String, nodes: MutableMap<String, Node>, slots: MutableMap<String, Slot>, keep: Set<String>) {
        if (id in keep) return
        val node = nodes.remove(id) ?: return
        node.slots.forEach { slotId -> slots.remove(slotId)?.children?.forEach { removeSubtree(it, nodes, slots, keep) } }
    }
}
