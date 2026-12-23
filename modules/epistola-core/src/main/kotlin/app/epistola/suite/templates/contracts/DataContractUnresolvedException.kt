// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

/**
 * Thrown when template [templateKey]'s data contract names a data type its version cannot resolve,
 * which only a draft can hold: releasing refuses it. [reason] says which.
 */
class DataContractUnresolvedException(val templateKey: String, val reason: String) : RuntimeException("The data contract of template $templateKey cannot be resolved: $reason")
