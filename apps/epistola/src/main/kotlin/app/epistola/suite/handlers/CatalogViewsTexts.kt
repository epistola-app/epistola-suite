// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.i18n.EpistolaMessageSource
import app.epistola.suite.i18n.Translator
import app.epistola.suite.i18n.UiLocaleProperties
import org.springframework.stereotype.Component

/** English from the base bundle, for code that runs without a request or an application context (tests, tools). */
internal object EnglishTexts {
    val translator: Translator by lazy {
        val properties = UiLocaleProperties()
        Translator(EpistolaMessageSource(properties), properties)
    }
}

/** Gives [CatalogViews], a singleton the handlers share, the application's [Translator]. */
@Component
class CatalogViewsTexts(translator: Translator) {
    init {
        CatalogViews.text = translator
    }
}
