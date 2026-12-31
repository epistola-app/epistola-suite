// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.merge

import app.epistola.suite.catalog.CatalogContent

/**
 * A rule a draft must still satisfy once a release is merged into it, contributed by the domain whose
 * rule it is (ADR 0039). It runs in the merge's transaction, on the draft as written, so a refusal
 * leaves nothing behind. Whether each reference resolves is judged for all ([MergeReferenceCheck]).
 */
fun interface MergeResultCheck {
    /** What the draft satisfied [before] the merge and does not [after] it, each as a sentence; empty when nothing. */
    fun broken(before: CatalogContent, after: CatalogContent): List<String>
}
