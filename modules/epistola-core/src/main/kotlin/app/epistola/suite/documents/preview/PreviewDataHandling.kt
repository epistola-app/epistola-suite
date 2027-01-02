// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents.preview

import app.epistola.generation.marking.DataFault
import app.epistola.generation.marking.DataMarking
import app.epistola.suite.templates.analysis.TemplatePathExtractor
import app.epistola.suite.templates.validation.ResolvedContract
import app.epistola.suite.templates.validation.TemplateDataAnalysis
import app.epistola.suite.templates.validation.TemplateDataAnalyzer
import app.epistola.suite.templates.validation.TemplateDataAnalyzer.Companion.pointerAndAncestors
import app.epistola.suite.templates.validation.TemplateDataFaults
import app.epistola.suite.templates.validation.TemplateDataInvalidException
import app.epistola.template.model.TemplateDocument
import org.springframework.stereotype.Component
import tools.jackson.databind.node.ObjectNode

/**
 * What a preview does with data that is missing, invalid or used (alpha, contract ADR 0013). A kind
 * that is not marked is treated as always: data with such a fault is refused, and used data looks as it
 * will in the document.
 */
data class PreviewDataHandling(
    val markMissing: Boolean = false,
    val markInvalid: Boolean = false,
    val markUsed: Boolean = false,
) {
    val marksNothing: Boolean get() = !markMissing && !markInvalid && !markUsed

    internal fun marks(kind: DataFault.Kind): Boolean = when (kind) {
        DataFault.Kind.MISSING -> markMissing
        DataFault.Kind.INVALID -> markInvalid
    }
}

/** Decides, for a preview that marks its data, whether it renders and what it marks. */
@Component
class PreviewDataMarker(
    private val faults: TemplateDataFaults,
    private val analyzer: TemplateDataAnalyzer,
    private val pathExtractor: TemplatePathExtractor,
) {
    /**
     * @param data The data after the contract's defaults are applied
     * @throws TemplateDataInvalidException when the data has a fault [handling] does not mark, naming only
     *   the fields with such a fault
     */
    fun marking(contract: ResolvedContract?, data: ObjectNode, template: TemplateDocument, handling: PreviewDataHandling): DataMarking = marking(contract, data, handling) { pathExtractor.extractReferencedPaths(template) }

    /** As above, for a caller that has the paths its template reads. */
    fun marking(contract: ResolvedContract?, data: ObjectNode, handling: PreviewDataHandling, referencedPaths: () -> Set<String>): DataMarking {
        val found = contract?.let { faults.find(it, data) }.orEmpty()
        val refused = found.filterNot { handling.marks(it.kind) }
        if (contract != null && refused.isNotEmpty()) {
            val analysis = analyzer.analyze(contract, data, referencedPaths())
            throw TemplateDataInvalidException(analysis.only(refused, handling), data)
        }
        return DataMarking(found, handling.markUsed)
    }

    /** What the caller has to solve. Naming what it asked to be marked would have it solve that too. */
    private fun TemplateDataAnalysis.only(refused: List<DataFault>, handling: PreviewDataHandling): TemplateDataAnalysis {
        if (!handling.markMissing && !handling.markInvalid) return this
        val missing = if (handling.markMissing) emptyList() else missingFields
        val named = missing.mapTo(mutableSetOf()) { it.path }
        // Looked up by path, never compared one by one: the data decides how many of either there are.
        val pointers = refused.map { it.pointer }.filterNotTo(mutableSetOf()) { it in named }
        val withoutField = pointers.toMutableSet()
        val solves = BooleanArray(invalidFields.size)
        val firstAt = HashMap<String, Int>()
        invalidFields.forEachIndexed { index, field ->
            firstAt.putIfAbsent(field.path, index)
            pointerAndAncestors(field.path).filter { it in pointers }.forEach { pointer ->
                solves[index] = true
                withoutField -= pointer
            }
        }
        // The analysis reports a choice between options, or a member that is not allowed, at the value around it.
        for (pointer in withoutField) {
            pointerAndAncestors(pointer).firstNotNullOfOrNull(firstAt::get)?.let { solves[it] = true }
        }
        return copy(missingFields = missing, invalidFields = invalidFields.filterIndexed { index, _ -> solves[index] })
    }
}
