// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/** The key of an enum constant's label, the same for a constant with a body and one without. */
@Tag("unit")
class EnumLabelsTest {
    @ShownOnScreen
    private enum class Shown {
        PLAIN,
        WITH_BODY {
            override fun toString() = "body"
        },
    }

    private enum class NotShown { ONE }

    @Test
    fun `a constant with a body is looked up under its enum, like one without`() {
        assertThat(EnumLabels.key(Shown.PLAIN)).isEqualTo("ep.label.Shown.PLAIN")
        assertThat(EnumLabels.key(Shown.WITH_BODY)).isEqualTo("ep.label.Shown.WITH_BODY")
        assertThat(EnumLabels.explanationKey(Shown.WITH_BODY)).isEqualTo("ep.label.Shown.WITH_BODY.explanation")
    }

    @Test
    fun `only an enum declared to be shown has labels`() {
        assertThat(EnumLabels.isShown(Shown.WITH_BODY)).isTrue()
        assertThat(EnumLabels.isShown(NotShown.ONE)).isFalse()
    }
}
