// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.catalog.commands.ReleaseReceipt
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.htmx.UiText
import app.epistola.suite.security.PermissionDeniedException

/**
 * What the catalog screens say when receiving a release would be refused for want of the publisher
 * role ([ReleaseReceipt], EPIS-2026-011), in the person's language.
 */
internal object ReleaseReceiptText {

    /** Why receiving a release into [catalog] would be refused for the caller, or null when it would not. */
    fun refusal(catalog: CatalogId): UiText? = ReleaseReceipt.refusal(catalog)?.let { UiText("ep.app.catalogs.publisher-needed") }

    /** What to say for [e] when it is that refusal, or null when it is another. */
    fun of(e: PermissionDeniedException): UiText? = if (ReleaseReceipt.isRefusal(e)) UiText("ep.app.catalogs.publisher-needed") else null
}
