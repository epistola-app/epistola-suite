// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.htmx.UiText
import app.epistola.suite.i18n.EpistolaMessageSource
import app.epistola.suite.i18n.Translator
import app.epistola.suite.i18n.UiLocaleProperties

/** This text in English, from the base bundle: for a test or a tool that reads a [UiText] without a request. */
internal fun UiText.english(): String = resolve(EnglishTexts.translator, java.util.Locale.ENGLISH)

/** English from the base bundle, for a caller with no request and no injected translator (a test, a tool). */
internal object EnglishTexts {
    val translator: Translator by lazy {
        val properties = UiLocaleProperties()
        Translator(EpistolaMessageSource(properties), properties)
    }
}
