// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation

import app.epistola.generation.pdf.RenderLimits
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * The budget of one render as a whole ([RenderLimits], EPIS-2026-009): how many nodes and loop
 * iterations it may render, and how long it may take. Layout time grows quadratically with the
 * number of elements, so without a budget one request could hold a render node for hours.
 *
 * A preview runs while someone waits for it, on a request thread, and anyone who may view the
 * template may ask for one, so it gets a shorter deadline than a generated document.
 */
@ConfigurationProperties(prefix = "epistola.generation.render-limits")
data class RenderLimitsProperties(
    /** Nodes rendered plus loop iterations, per rendering pass. */
    val maxElements: Int = RenderLimits.DEFAULT_MAX_ELEMENTS,
    /** How long rendering a generated document may take. */
    val generationTimeout: Duration = RenderLimits.DEFAULT_TIMEOUT,
    /** How long rendering a preview may take. */
    val previewTimeout: Duration = Duration.ofSeconds(5),
) {
    fun forPurpose(purpose: RenderPurpose): RenderLimits = RenderLimits(
        maxElements = maxElements,
        timeout = if (purpose == RenderPurpose.PREVIEW) previewTimeout else generationTimeout,
    )
}

/**
 * Why a document is rendered: a generated document, a preview someone is waiting for, or the preview on
 * an interactive form. The last has the generated document's deadline, since it tells the person whether
 * the document they are about to submit can be made; the form's own limits bound how many there are.
 */
enum class RenderPurpose { GENERATION, PREVIEW, FORM_PREVIEW }
