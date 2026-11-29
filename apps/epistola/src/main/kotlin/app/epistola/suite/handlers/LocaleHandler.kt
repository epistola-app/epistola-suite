// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.htmx.UiLocaleResolver
import app.epistola.suite.i18n.UiLocaleProperties
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import java.net.URI

/**
 * The language switch (ADR 0055 §5): `POST /ui/locale` with a `locale` form field. It is a UI route,
 * reachable signed out too (the login page carries the switch), and CSRF-protected like any form.
 *
 * The choice goes into the session only for now; storing it on the user comes later. An HTMX request
 * is answered with `HX-Refresh` so no fragment is left in the old language; a plain form post is
 * redirected back to where it came from.
 */
@Component
class LocaleHandler(
    private val properties: UiLocaleProperties,
    private val resolver: UiLocaleResolver,
) {
    fun switch(request: ServerRequest): ServerResponse {
        val servletRequest = request.servletRequest()
        val locale = properties.offeredOrNull(servletRequest.getParameter("locale"))
            ?: return ServerResponse.badRequest().build()
        resolver.setLocale(servletRequest, null, locale)

        if (servletRequest.getHeader("HX-Request") == "true") {
            return ServerResponse.ok().header("HX-Refresh", "true").build()
        }
        val target = safeRedirectTarget(servletRequest.getParameter("redirect"), servletRequest.getHeader("Referer"), servletRequest.serverName)
        return ServerResponse.status(HttpStatus.SEE_OTHER).location(URI.create(target)).build()
    }
}

/**
 * Where to send a plain form post of the language switch: the `redirect` field, else the `Referer`
 * when it is this host, else `/`. Only a relative path on this application is ever returned, never a
 * scheme, a host, a protocol-relative `//` or a backslash trick.
 */
internal fun safeRedirectTarget(redirect: String?, referer: String?, host: String?): String {
    fun relative(candidate: String?): String? {
        if (candidate.isNullOrEmpty() || !candidate.startsWith("/") || candidate.startsWith("//")) return null
        if (candidate.any { it == '\\' || it.code < 0x20 || it.code == 0x7f }) return null
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        return if (uri.scheme == null && uri.host == null) candidate else null
    }

    relative(redirect)?.let { return it }
    val fromReferer = runCatching { URI(referer ?: return@runCatching null) }.getOrNull()
    if (fromReferer != null && fromReferer.host != null && fromReferer.host == host) {
        val path = fromReferer.rawPath.orEmpty() + (fromReferer.rawQuery?.let { "?$it" } ?: "")
        relative(path)?.let { return it }
    }
    return "/"
}
