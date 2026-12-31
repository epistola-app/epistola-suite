// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.marking

/**
 * What a preview marks in the document it renders (contract ADR 0013). A render without one draws no
 * markings and evaluates its expressions untraced, so real documents never pass it.
 *
 * Whether data with faults may render at all is the caller's decision: it passes only the faults it
 * wants marked, and refuses the data when there are others.
 *
 * @property faults Where the data breaks its data contract
 * @property markUsage Whether to mark every place that uses the data
 */
data class DataMarking(
    val faults: List<DataFault> = emptyList(),
    val markUsage: Boolean = false,
)

/**
 * One place where the data breaks its data contract.
 *
 * @property pointer JSON Pointer (RFC 6901) into the data
 * @property lacking What the value has too little of; null when the value as a whole is at fault
 */
data class DataFault(
    val pointer: String,
    val kind: Kind,
    val lacking: Lacking? = null,
) {
    enum class Kind {
        /** Required and not supplied yet: absent, or an empty value the contract refuses. */
        MISSING,

        /** Supplied, and wrong. */
        INVALID,
    }

    sealed interface Lacking {
        /** The list needs [count] more items; the ones it has are fine. */
        data class Items(val count: Int) : Lacking

        /** The object needs more members; the ones it has are fine. */
        data object Members : Lacking
    }
}

/** JSON Pointers into the data, and how a marking shows them. */
internal object DataPointers {
    fun child(parent: String, key: String): String = "$parent/${key.replace("~", "~0").replace("/", "~1")}"

    fun child(parent: String, index: Int): String = "$parent/$index"

    /** Every place around one of [pointers], none of [pointers] itself unless it is around another. */
    fun ancestors(pointers: Iterable<String>): Set<String> = buildSet {
        for (pointer in pointers) {
            var at = pointer
            while (at.isNotEmpty()) {
                at = at.substringBeforeLast('/')
                if (!add(at)) break
            }
        }
    }

    /** `/items/2/unit price` as `items[2].unit price`. */
    fun readable(pointer: String): String = if (pointer.isEmpty()) {
        "the data"
    } else {
        pointer.substring(1).split('/').joinToString("") { token ->
            if (token.isNotEmpty() && token.all { it in '0'..'9' }) "[$token]" else ".${token.replace("~1", "/").replace("~0", "~")}"
        }.removePrefix(".")
    }
}
