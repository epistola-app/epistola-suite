// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.releases

import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Which presets a catalog can declare; one kept from 1.x that breaks the rules can still be read. */
class CatalogPresetTest {
    private fun refused(key: String, name: String): Boolean {
        val preset = CatalogPreset(key, name)
        return runCatching { preset.requireValid() }.exceptionOrNull() is ValidationException
    }

    @Test
    fun `the key and the name are held to their form and length`() {
        assertThat(refused("k".repeat(CatalogPreset.MAX_KEY_LENGTH), "n".repeat(CatalogPreset.MAX_NAME_LENGTH))).isFalse()
        assertThat(refused("side-note-2", "Side note")).isFalse()

        for (key in listOf("", "Side Note", "sideNote", "k".repeat(CatalogPreset.MAX_KEY_LENGTH + 1))) {
            assertThat(refused(key, "Name")).`as`("key '$key'").isTrue()
        }
        for (name in listOf("", " ", "n".repeat(CatalogPreset.MAX_NAME_LENGTH + 1))) {
            assertThat(refused("note", name)).`as`("name '$name'").isTrue()
        }
    }
}
