// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.merge

import app.epistola.suite.catalog.CatalogContent
import app.epistola.suite.catalog.releases.ContentVersion
import org.jdbi.v3.core.Handle

/**
 * A rule a draft must still satisfy once a release is merged into it, contributed by the domain whose
 * rule it is (ADR 0039). It runs in the merge's transaction, on the draft as it was and as written, so
 * a refusal leaves nothing behind. Whether each reference resolves is judged for all ([MergeReferenceCheck]).
 */
interface MergeResultCheck {
    /**
     * Holds what the merged draft [at], now [content], relies on until the merge is done: a change to
     * it is waited for, so [problems] sees it, or waits and sees the merge.
     */
    fun hold(handle: Handle, at: ContentVersion, content: CatalogContent)

    /**
     * What draft [at], holding [content], does not satisfy as the database has it now, each as a
     * sentence. The merge is refused for those it did not have before.
     */
    fun problems(handle: Handle, at: ContentVersion, content: CatalogContent): Set<String>
}
