// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import app.epistola.suite.i18n.UiLocaleProperties
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import org.springframework.web.servlet.LocaleResolver
import java.util.Locale

/**
 * Which language the interface is in for a request (ADR 0057 §5). Spring's `localeResolver` bean
 * (the name `TenantLocaleResolver`, which picks the language of a *document*, deliberately avoids).
 *
 * In order, and only ever an offered language ([UiLocaleProperties.locales]):
 *
 * 1. an explicit locale a caller put on the request ([EXPLICIT_ATTRIBUTE]): an embedding host knows
 *    its user's language. Nothing sets it yet; it fixes the order before something does;
 * 2. the session's locale, an attribute holding a plain language tag, written by the language switch;
 * 3. the browser's `Accept-Language`, matched against the offered languages;
 * 4. [UiLocaleProperties.defaultLocale].
 *
 * A session value that is no longer offered (an operator switched the language off) is skipped. The
 * JVM's default locale is never consulted.
 */
@Component("localeResolver")
class UiLocaleResolver(private val properties: UiLocaleProperties) : LocaleResolver {

    override fun resolveLocale(request: HttpServletRequest): Locale = properties.offeredOrNull((request.getAttribute(EXPLICIT_ATTRIBUTE) as? Locale)?.toLanguageTag())
        ?: properties.offeredOrNull(request.getSession(false)?.getAttribute(SESSION_ATTRIBUTE) as? String)
        ?: acceptLanguage(request)
        ?: properties.offeredOrNull(properties.defaultLocale)
        ?: properties.default

    /** Remembers [locale] in the session; null forgets the choice. A language that is not offered is refused. */
    override fun setLocale(request: HttpServletRequest, response: HttpServletResponse?, locale: Locale?) {
        if (locale == null) {
            request.getSession(false)?.removeAttribute(SESSION_ATTRIBUTE)
            return
        }
        val offered = requireNotNull(properties.offeredOrNull(locale.toLanguageTag())) { "Language '${locale.toLanguageTag()}' is not offered" }
        request.session.setAttribute(SESSION_ATTRIBUTE, offered.toLanguageTag())
    }

    private fun acceptLanguage(request: HttpServletRequest): Locale? {
        // Not request.locales: with no header the servlet container answers with the server's own locale.
        val header = request.getHeader("Accept-Language")?.takeIf { it.isNotBlank() } ?: return null
        val ranges = try {
            Locale.LanguageRange.parse(header)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return Locale.lookup(ranges, properties.offered)
    }

    companion object {
        /** The session attribute holding the chosen language as a plain BCP-47 tag (Spring Session serialises it as a String). */
        const val SESSION_ATTRIBUTE = "app.epistola.suite.ui.locale"

        /** A request attribute (a [Locale]) that wins over every other source. The seam for an embedding host. */
        const val EXPLICIT_ATTRIBUTE = "app.epistola.suite.ui.explicitLocale"
    }
}
