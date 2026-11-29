// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.i18n.Translator

/** Names as a sentence reads them: "Letters", "Letters and Invoices", "Letters, Invoices and Memos". */
fun Translator.names(names: List<String>): String = when (names.size) {
    0 -> ""
    1 -> names.single()
    else -> t("ep.app.list.last", names.dropLast(1).joinToString(", "), names.last())
}
