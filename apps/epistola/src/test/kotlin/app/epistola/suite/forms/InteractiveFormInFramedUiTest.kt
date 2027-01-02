// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.forms

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource

/**
 * A form that returns to this installation's own UI, where that may itself be in a frame (ADR 0015):
 * it goes back there inside the frame, unless the form can be on a page that may not show the UI.
 */
@TestPropertySource(properties = ["epistola.embedding.enabled=true", "epistola.embedding.allowed-parent-origins=https://training.example.org"])
class InteractiveFormInFramedUiTest : FormInFrameTestBase() {

    @Test
    fun `a form opened from the framed UI returns to it inside the frame`() {
        for (allowed in listOf(emptyList(), listOf(TRAINING))) {
            assertThat(cancelled(allowed)).`as`("$allowed").startsWith("$OWN_PAGE?")
        }
    }

    @Test
    fun `a form that another page may show ends on its closing page, as that page may not show the UI`() {
        val location = cancelled(listOf(ALLOWED))

        assertThat(location).startsWith("/forms/")
        val ended = get(location, session, inFrame = true)
        assertFramedBy(ended, "$TRAINING $ALLOWED")
        assertThat(ended.message()).containsEntry("type", "closed").containsEntry("outcome", "cancelled")
        assertThat(ended.body()).`as`("the way back, in the whole window").contains("href=\"$OWN_PAGE\"", "target=\"_top\"")
    }

    private lateinit var session: String

    /** Where the browser goes after cancelling, in a frame, a form of an application that allows [embedOrigins]. */
    private fun cancelled(embedOrigins: List<String>): String {
        val request = forms(*embedOrigins.toTypedArray(), returnUrl = OWN_PAGE).ask()
        session = get(request.link(), inFrame = true).session()
        val guard = guardOf(get(request.path(), session, inFrame = true))
        return post("${request.path()}/cancel", session, "guard" to guard, inFrame = true).headers().firstValue("Location").orElseThrow()
    }

    private companion object {
        const val TRAINING = "https://training.example.org"
        const val OWN_PAGE = "https://suite.test/tenants"
    }
}
