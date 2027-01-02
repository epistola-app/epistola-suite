// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import app.epistola.suite.api.v1.ApiProblemType
import app.epistola.suite.api.v1.ApiProblemTypes
import app.epistola.suite.api.v1.UiProblemTypes
import app.epistola.suite.api.v1.problemInstance
import app.epistola.suite.i18n.ErrorTexts
import app.epistola.suite.i18n.Translator
import app.epistola.suite.validation.ValidationException
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.LocaleResolver
import tools.jackson.databind.ObjectMapper
import java.sql.SQLException
import java.util.Locale

/**
 * Catches all exceptions from UI request processing and translates them into
 * appropriate HTTP error responses, preventing Tomcat from rendering raw stacktraces.
 *
 * One structured envelope, content-negotiated by whether the caller wants HTML or data:
 *  - **Structured callers** (a request that `Accept`s `application/json` /
 *    `application/problem+json`, or an HTMX request) → an RFC 9457 `application/problem+json`
 *    body (`type`/`title`/`status`/`detail`/`instance`) whose `type` URI matches the REST
 *    API's [ApiProblemTypes] registry. Never leaks a stacktrace.
 *  - **HTML navigations** (everything else — a browser loading a page) → container
 *    `sendError` so the browser gets an error page rather than raw JSON.
 *
 * Known domain exceptions map to a specific problem type and the status this UI surface
 * has historically used; unknown exceptions become an opaque 500 — details are logged
 * server-side only.
 *
 * REST API requests (under /api) are excluded — they have their own @RestControllerAdvice.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
class UiExceptionFilter(
    private val objectMapper: ObjectMapper,
    private val translator: Translator,
    private val errorTexts: ErrorTexts,
    private val localeResolver: LocaleResolver,
) : OncePerRequestFilter() {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Resolved error: the HTTP status to use, the problem `type`/`title`, and the detail. */
    private data class UiError(val status: Int, val type: ApiProblemType, val detail: String)

    override fun shouldNotFilter(request: HttpServletRequest): Boolean = request.requestURI.startsWith("/api/")

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        try {
            filterChain.doFilter(request, response)
        } catch (ex: Exception) {
            // This filter runs outside the dispatcher, so the request's language is resolved here.
            val error = resolve(ex, localeResolver.resolveLocale(request))
            if (wantsProblemDetail(request)) {
                // RFC 9457 problem+json — same `type` URI as the REST API, no stacktrace.
                response.status = error.status
                response.contentType = MediaType.APPLICATION_PROBLEM_JSON_VALUE
                response.writer.write(objectMapper.writeValueAsString(problemBody(request, error)))
            } else {
                // HTML navigation: let the container render an error page.
                response.sendError(error.status, error.detail)
            }
        }
    }

    private fun problemBody(request: HttpServletRequest, error: UiError): Map<String, Any?> = linkedMapOf(
        "type" to error.type.type.toString(),
        "title" to error.type.title,
        "status" to error.status,
        "detail" to error.detail,
        "instance" to request.problemInstance().toString(),
    )

    /**
     * Maps an exception to its status, problem type, and user-facing detail. Add new
     * mappings here as simple class-name checks to avoid coupling this filter to every
     * domain module. The status is the one this UI surface has historically returned
     * (e.g. read-only catalog → 403), independent of the type's canonical REST status.
     */
    private fun resolve(ex: Throwable, locale: Locale): UiError {
        // Safety net (#608): an over-length value that slipped past validation and hit a
        // VARCHAR(n) column throws a PostgreSQL string-truncation (SQLSTATE 22001). Map it
        // to a 400 so it never renders as an opaque 500. 22001 carries no column info, so
        // this stays a form-level message rather than a field error. Checked against the
        // full chain (not the unwrapped leaf) so the SQLException is found wherever it sits.
        findSqlState(ex, "22001")?.let { truncation ->
            log.warn("Over-length input rejected by the database (SQLSTATE 22001) reason=\"{}\"", truncation.message)
            return UiError(400, ApiProblemTypes.BAD_REQUEST, translator.t(locale, "ep.app.error.value-too-long"))
        }
        // A NUL character (`\u0000`) in a value: PostgreSQL stores none in text (SQLSTATE 22021,
        // "invalid byte sequence"). The input is wrong, not the server, as on the REST API.
        findSqlState(ex, "22021")?.let { encoding ->
            log.warn("Input the database cannot store rejected (SQLSTATE 22021) reason=\"{}\"", encoding.message)
            return UiError(400, ApiProblemTypes.BAD_REQUEST, translator.t(locale, "ep.app.error.value-not-storable"))
        }
        // The same in JSON, such as a form's data: jsonb takes no `\u0000` (SQLSTATE 22P05). This error
        // quotes the JSON it was in, so its message is not logged.
        findSqlState(ex, "22P05")?.let {
            log.warn("JSON the database cannot store rejected (SQLSTATE 22P05)")
            return UiError(400, ApiProblemTypes.BAD_REQUEST, translator.t(locale, "ep.app.error.value-not-storable"))
        }
        val cause = unwrap(ex)
        return when (cause::class.simpleName) {
            "TenantAccessDeniedException" -> {
                log.warn("Tenant access denied reason=\"{}\"", cause.message)
                UiError(403, ApiProblemTypes.FORBIDDEN, translator.t(locale, "ep.app.error.tenant-access-denied"))
            }

            "PermissionDeniedException" -> {
                log.warn("Permission denied reason=\"{}\"", cause.message)
                UiError(403, ApiProblemTypes.FORBIDDEN, translator.t(locale, "ep.app.error.permission-denied"))
            }

            "PlatformAccessDeniedException" -> {
                log.warn("Platform access denied reason=\"{}\"", cause.message)
                UiError(403, ApiProblemTypes.FORBIDDEN, translator.t(locale, "ep.app.error.platform-access-denied"))
            }

            "ValidationException" -> {
                // Command validation that a handler chose not to catch and re-render: the input
                // was wrong, not the server. Without this it would surface as an opaque 500.
                log.warn("Validation failed on UI request reason=\"{}\"", cause.message)
                UiError(400, ApiProblemTypes.BAD_REQUEST, (cause as? ValidationException)?.let { errorTexts.of(it, locale) } ?: cause.message ?: translator.t(locale, "ep.app.error.request-invalid"))
            }

            "CatalogReleaseNotFoundException" -> {
                log.warn("Catalog version not found reason=\"{}\"", cause.message)
                UiError(404, UiProblemTypes.CATALOG_VERSION_NOT_FOUND, byCode(UiProblemTypes.CATALOG_VERSION_NOT_FOUND, cause, "The catalog has no such release or draft.", locale))
            }

            "CatalogReleaseIsReleasedException" -> {
                log.warn("Write to a released catalog version reason=\"{}\"", cause.message)
                UiError(409, UiProblemTypes.CATALOG_VERSION_RELEASED, byCode(UiProblemTypes.CATALOG_VERSION_RELEASED, cause, "This release is published and cannot change.", locale))
            }

            "CatalogReleaseHeldException" -> {
                log.warn("Discarding a draft refused reason=\"{}\"", cause.message)
                UiError(409, UiProblemTypes.CATALOG_VERSION_HELD, byCode(UiProblemTypes.CATALOG_VERSION_HELD, cause, "The draft holds what something else uses.", locale))
            }

            "CatalogReadOnlyException" -> {
                log.warn("Catalog read-only reason=\"{}\"", cause.message)
                UiError(403, ApiProblemTypes.CATALOG_READ_ONLY, byCode(ApiProblemTypes.CATALOG_READ_ONLY, cause, "This catalog is read-only.", locale))
            }

            else -> {
                log.error("Unhandled exception on UI request exception={} reason=\"{}\"", cause::class.simpleName, cause.message, cause)
                UiError(500, ApiProblemTypes.INTERNAL_ERROR, translator.t(locale, "ep.app.error.unexpected"))
            }
        }
    }

    /**
     * The detail of a known error with a problem type of its own: `ep.error.<problem code>` in
     * [locale] when a language translates it, else the exception's English message (or
     * [defaultEnglish]), as before. A translation of these has no values to show, since the
     * exception carries none apart from its English text.
     */
    private fun byCode(type: ApiProblemType, cause: Throwable, defaultEnglish: String, locale: Locale): String = errorTexts.ofCode(type.code, locale, cause.message ?: defaultEnglish)

    /**
     * The PostgreSQL error with [sqlState] in the failure chain, or null if there is none: 22001
     * for an over-length value that reached a `VARCHAR(n)` column, 22021 for a NUL in a string, 22P05 for one in JSON.
     */
    private fun findSqlState(ex: Throwable, sqlState: String): SQLException? {
        var c: Throwable? = ex
        while (c != null) {
            if (c is SQLException && c.sqlState == sqlState) return c
            c = c.cause
        }
        return null
    }

    /** Unwrap nested exceptions (e.g. from Spring's NestedServletException). */
    private fun unwrap(ex: Throwable): Throwable = ex.cause?.let { unwrap(it) } ?: ex
}

/**
 * Whether a UI request prefers a structured problem body over an HTML page: it accepts JSON /
 * problem+json, or is an HTMX request. Shared by [UiExceptionFilter] and the UI security
 * chain's exception handling so every UI error path content-negotiates the same way.
 */
fun wantsProblemDetail(request: HttpServletRequest): Boolean {
    val accept = request.getHeader("Accept").orEmpty()
    return accept.contains(MediaType.APPLICATION_JSON_VALUE) ||
        accept.contains(MediaType.APPLICATION_PROBLEM_JSON_VALUE) ||
        request.getHeader("HX-Request") == "true"
}
