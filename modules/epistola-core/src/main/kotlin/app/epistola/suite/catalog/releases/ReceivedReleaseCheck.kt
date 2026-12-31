// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.releases

import app.epistola.suite.catalog.CatalogContent

/**
 * A rule a received release must satisfy together with the releases it uses, contributed by the
 * domain whose rule it is (ADR 0039). Its archive was judged on its own before, without them; this
 * runs once the release and what it pins are recorded, inside the import's transaction, so a refusal
 * leaves nothing behind.
 */
fun interface ReceivedReleaseCheck {
    /**
     * [content] is what the release, recorded as [at], holds as its archive carries it.
     *
     * @throws app.epistola.suite.validation.ValidationException naming what does not satisfy the rule.
     */
    fun requireSatisfied(at: ContentVersion, content: CatalogContent)
}
