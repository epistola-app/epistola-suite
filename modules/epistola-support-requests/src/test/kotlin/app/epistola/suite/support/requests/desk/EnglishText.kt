// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.support.requests.desk

import app.epistola.suite.htmx.UiText
import app.epistola.suite.i18n.EpistolaMessageSource
import app.epistola.suite.i18n.Translator
import app.epistola.suite.i18n.UiLocaleProperties
import java.util.Locale

/** This text in English, from the real bundles: a test fixture, so production holds no second message source. */
internal fun UiText.english(): String = resolve(EnglishText.translator, Locale.ENGLISH)

internal object EnglishText {
    val translator: Translator by lazy {
        val properties = UiLocaleProperties()
        Translator(EpistolaMessageSource(properties), properties)
    }
}
