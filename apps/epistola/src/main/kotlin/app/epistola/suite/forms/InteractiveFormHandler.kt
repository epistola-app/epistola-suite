// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.forms

import app.epistola.suite.common.ids.GenerationRequestKey
import app.epistola.suite.documents.commands.CancelFormOutcome
import app.epistola.suite.documents.commands.CancelInteractiveForm
import app.epistola.suite.documents.commands.RedeemFormLink
import app.epistola.suite.documents.commands.SubmitFormOutcome
import app.epistola.suite.documents.commands.SubmitInteractiveForm
import app.epistola.suite.documents.interactive.FormDefinition
import app.epistola.suite.documents.interactive.FormSession
import app.epistola.suite.documents.interactive.InteractiveFormLinks
import app.epistola.suite.documents.interactive.InteractiveGenerationProperties
import app.epistola.suite.documents.interactive.Origins
import app.epistola.suite.documents.queries.FormPreviewOutcome
import app.epistola.suite.documents.queries.FormTextOptionsOutcome
import app.epistola.suite.documents.queries.GetEndedForm
import app.epistola.suite.documents.queries.GetFormEmbedOrigins
import app.epistola.suite.documents.queries.GetFormTextOptions
import app.epistola.suite.documents.queries.GetInteractiveForm
import app.epistola.suite.documents.queries.GetInteractiveFormSize
import app.epistola.suite.documents.queries.InteractiveFormView
import app.epistola.suite.documents.queries.PreviewInteractiveForm
import app.epistola.suite.embedding.EmbeddingProperties
import app.epistola.suite.htmx.UiLocaleResolver
import app.epistola.suite.htmx.UiText
import app.epistola.suite.i18n.Translator
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.validation.TemplateDataAnalysis
import app.epistola.suite.time.EpistolaClock
import app.epistola.suite.validation.ValidationException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseCookie
import org.springframework.stereotype.Component
import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.net.URI
import java.sql.SQLException
import java.time.Duration
import java.util.Base64
import java.util.Locale
import java.util.UUID

/**
 * The form page (contract ADR 0011, link rules amended by epistola-contract#134).
 *
 * - `GET /forms/{id}?authCode=…` redeems the link into a form session, sets it as a cookie scoped to
 *   this form's path and redirects to the clean URL, so the code never stays in the address bar, the
 *   history or a bookmark. A code works once.
 * - `GET /forms/{id}` shows the form, or how it ended, on that session, and renews it.
 * - `POST …/submit`, `…/cancel` and `…/preview` act on the session, each carrying the form guard the
 *   page rendered, so a post another site makes cannot act for the person.
 *
 * **In a frame** (#1746): the pages its application allows may show the form inside themselves
 * ([FormFrame]). Its cookie is then one the browser sends there, and where the form would send the
 * browser back to the caller, it tells the page around it instead (`interactive-form-embed.js`).
 *
 * The core commands check the session themselves; this handler only moves it between the cookie and
 * them. Anything that is not a live session on an existing form gets one neutral page, so the page
 * does not tell which request ids exist. Neither the code nor the session is ever logged.
 */
@Component
class InteractiveFormHandler(
    private val links: InteractiveFormLinks,
    private val properties: InteractiveGenerationProperties,
    private val objectMapper: ObjectMapper,
    private val embeddingProperties: EmbeddingProperties,
    private val translator: Translator,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun page(request: ServerRequest): ServerResponse {
        val requestId = request.requestIdOrNull() ?: return gone()
        request.param(AUTH_CODE).orElse(null)?.let { code ->
            // A page around the form that loads again asks for the same link, used by then: the person's session still opens it.
            val session = RedeemFormLink(requestId, code).execute()
                ?: return if (request.session(requestId) != null) seeOther("/forms/${requestId.value}") else gone()
            val frame = request.frame(requestId, session.token)
            return ServerResponse.status(HttpStatus.SEE_OTHER)
                .location(URI.create("/forms/${requestId.value}"))
                .header(HttpHeaders.SET_COOKIE, sessionCookie(requestId, session, frame).toString())
                .header(CONTENT_SECURITY_POLICY, frame.contentSecurityPolicy())
                .headers(::privatePage)
                .build()
        }
        val session = request.session(requestId) ?: return gone()
        return when (val view = GetInteractiveForm(requestId, session).query()) {
            null -> gone()
            is InteractiveFormView.Closed -> closed(request, view, request.frame(requestId, session))
            is InteractiveFormView.Open -> open(request, view, HttpStatus.OK, view.data, view.analysis)
        }
    }

    fun submit(request: ServerRequest): ServerResponse {
        val (requestId, session) = request.guardedSession() ?: return goneFromPage(request)
        val submitted = request.param("data").orElse("").toByteArray()
        val data = readData(submitted) ?: return unreadable()
        val frame = request.frame(requestId, session)
        return answering(request, frame, requestId, session) {
            tooLarge(request, requestId, session, submitted.size, data) ?: when (val outcome = SubmitInteractiveForm(requestId, session, data).execute()) {
                null -> gone()

                is SubmitFormOutcome.Submitted -> leave(frame, requestId, outcome.redirectUrl)

                is SubmitFormOutcome.Closed -> seeOther("/forms/${requestId.value}")

                is SubmitFormOutcome.Invalid -> {
                    // Shown again with what the person typed and why it was refused; nothing was stored.
                    val view = GetInteractiveForm(requestId, session).query() as? InteractiveFormView.Open
                    if (view == null) gone() else open(request, view, HttpStatus.UNPROCESSABLE_CONTENT, data, outcome.analysis)
                }
            }
        }
    }

    /**
     * What a submit of [size] bytes gets when that is more than [requestId]'s form takes back: the form
     * again with what the person typed, so they can shorten it. Null when it is not.
     */
    private fun tooLarge(request: ServerRequest, requestId: GenerationRequestKey, session: String, size: Int, data: ObjectNode): ServerResponse? {
        if (size <= properties.maxDataSize.toBytes()) return null
        val form = GetInteractiveFormSize(requestId, session).query() ?: return gone()
        if (!form.open || size <= sizeLimit(form.bytes)) return null
        val view = GetInteractiveForm(requestId, session).query() as? InteractiveFormView.Open ?: return gone()
        return open(request, view, HttpStatus.CONTENT_TOO_LARGE, data, analysis = null)
    }

    fun cancel(request: ServerRequest): ServerResponse {
        val (requestId, session) = request.guardedSession() ?: return goneFromPage(request)
        val frame = request.frame(requestId, session)
        return answering(request, frame, requestId, session) {
            when (val outcome = CancelInteractiveForm(requestId, session).execute()) {
                null -> gone()
                is CancelFormOutcome.Cancelled -> leave(frame, requestId, outcome.redirectUrl)
                is CancelFormOutcome.Closed -> seeOther("/forms/${requestId.value}")
            }
        }
    }

    fun preview(request: ServerRequest): ServerResponse {
        val requestId = request.requestIdOrNull() ?: return gone()
        val session = request.postSession(requestId) ?: return gone()
        val guard = request.headers().firstHeader(GUARD_HEADER)
        if (guard == null || !links.isFormGuard(requestId, guard)) return gone()
        val body = readBody(request, requestId, session) { return it }
        val data = readData(body) ?: return unreadable()
        return when (val outcome = PreviewInteractiveForm(requestId, session, data).query()) {
            null, is FormPreviewOutcome.Closed -> gone()

            is FormPreviewOutcome.Rendered -> previewAnswer(HttpStatus.OK, "rendered", outcome.missing?.let(::stillMissing).orEmpty(), outcome.missing != null, outcome.pdf)

            is FormPreviewOutcome.Invalid -> previewAnswer(HttpStatus.UNPROCESSABLE_CONTENT, "wrong", problems(outcome.wrong) + stillMissing(outcome.missing), true)

            FormPreviewOutcome.Unrenderable -> previewAnswer(HttpStatus.UNPROCESSABLE_CONTENT, "unrenderable")

            // The page says the preview could not be had, and holds nothing against the data.
            FormPreviewOutcome.TimedOut -> ServerResponse.status(HttpStatus.SERVICE_UNAVAILABLE).headers(::privatePage).build()

            FormPreviewOutcome.Limited -> ServerResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, "10")
                .headers(::privatePage)
                .build()
        }
    }

    /**
     * `POST …/text-options` — the texts one rich-text field offers (ADR 0059, docs/standard-texts.md),
     * each filled in from the data the person has filled in so far, its values marked:
     * `{ "field": "decision", "data": { … } }`. A field
     * that offers nothing, or standard texts being off, answers 404 like anything else not there: the
     * page then offers no choice.
     */
    fun textOptions(request: ServerRequest): ServerResponse {
        val requestId = request.requestIdOrNull() ?: return gone()
        val session = request.postSession(requestId) ?: return gone()
        val guard = request.headers().firstHeader(GUARD_HEADER)
        if (guard == null || !links.isFormGuard(requestId, guard)) return gone()
        val read = readBody(request, requestId, session) { return it }
        val body = runCatching { objectMapper.readValue(read, ObjectNode::class.java) }.getOrNull()
        val field = body?.get("field")?.takeIf { it.isString }?.asString()
        val data = body?.get("data")?.takeIf { it.isObject }
        if (field == null || data == null) return ServerResponse.badRequest().headers(::privatePage).build()
        val outcome = try {
            @Suppress("UNCHECKED_CAST")
            GetFormTextOptions(requestId, session, field, objectMapper.convertValue(data, Map::class.java) as Map<String, Any?>).query()
        } catch (_: ValidationException) {
            return ServerResponse.notFound().headers(::privatePage).build()
        }
        return when (outcome) {
            null, is FormTextOptionsOutcome.Closed -> gone()

            is FormTextOptionsOutcome.Offered -> ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .headers(::privatePage)
                .body(
                    mapOf(
                        "total" to outcome.options.total,
                        "texts" to outcome.options.texts.map {
                            mapOf(
                                "key" to it.key,
                                "catalog" to it.catalog,
                                "name" to it.name,
                                "description" to it.description,
                                "tags" to it.tags,
                                "content" to it.content,
                                "placeholders" to it.placeholders.map { placeholder ->
                                    mapOf("id" to placeholder.id, "label" to placeholder.label, "status" to placeholder.status.wire, "value" to placeholder.value)
                                },
                                "summary" to mapOf("found" to it.summary.found, "missing" to it.summary.missing, "blanks" to it.summary.blanks),
                            )
                        },
                    ),
                )
        }
    }

    /** What the page reads of a preview: how it went, what is wrong or missing where, and the PDF. */
    private fun previewAnswer(status: HttpStatus, outcome: String, problems: List<Map<String, String>> = emptyList(), incomplete: Boolean = false, pdf: ByteArray? = null) = ServerResponse.status(status)
        .contentType(MediaType.APPLICATION_JSON)
        .headers(::privatePage)
        .body(mapOf("outcome" to outcome, "incomplete" to incomplete, "problems" to problems, "pdf" to pdf?.let(Base64.getEncoder()::encodeToString)))

    private fun stillMissing(paths: List<String>): List<Map<String, String>> = paths.map { mapOf("path" to it, "message" to translator.t("ep.app.form.fill-this-in"), "kind" to "missing") }

    /**
     * The body of [request], read no further than what [requestId]'s form takes back; [refuse]d when
     * there is more, or when a form that took more than the limit is no longer there or open.
     */
    private inline fun readBody(request: ServerRequest, requestId: GenerationRequestKey, session: String, refuse: (ServerResponse) -> Nothing): ByteArray {
        // One byte past the limit is enough to know, whether or not the body says how long it is.
        val limit = properties.maxDataSize.toBytes().toInt()
        val input = request.servletRequest().inputStream
        val body = input.readNBytes(limit + 1)
        if (body.size <= limit) return body
        val form = GetInteractiveFormSize(requestId, session).query()?.takeIf { it.open } ?: refuse(gone())
        val extended = sizeLimit(form.bytes)
        val whole = body + input.readNBytes(extended + 1 - body.size)
        if (whole.size > extended) refuse(ServerResponse.status(HttpStatus.CONTENT_TOO_LARGE).headers(::privatePage).build())
        return whole
    }

    /**
     * The most bytes of data the page may send back for a form opened with [callerBytes] of it: the
     * caller's own data does not count, since the person cannot make that any smaller.
     */
    private fun sizeLimit(callerBytes: Int): Int = properties.maxDataSize.toBytes().toInt() + callerBytes

    /** The page with [data] and what [analysis] says of it; without one, the data is too large to look at. */
    private fun open(request: ServerRequest, view: InteractiveFormView.Open, status: HttpStatus, data: ObjectNode, analysis: TemplateDataAnalysis?): ServerResponse {
        // The page speaks the form's own language, else the tenant's default, matched by language to one the interface offers (ADR 0057); the person
        // arrives from another application with no session of ours, so nothing else says what they read.
        request.answerIn(view.pageLocale)
        val frame = request.frame(view.requestId, view.session.token)
        val model = mapOf(
            "requestId" to view.requestId.value.toString(),
            "title" to view.title,
            "instructions" to view.instructions,
            "links" to view.links,
            "lang" to view.pageLocale,
            "expiresAt" to view.expiresAt,
            "returnUrl" to view.returnUrl,
            "guard" to links.formGuard(view.requestId),
            "definition" to scriptJson(definitionJson(view.definition)),
            "data" to objectMapper.writeValueAsString(data),
            "problems" to scriptJson(analysis?.let(::problems).orEmpty()),
            "hasProblems" to (analysis != null && !analysis.valid && status != HttpStatus.OK),
            "tooLarge" to (analysis == null),
            "maxBytes" to sizeLimit(objectMapper.writeValueAsBytes(view.data).size),
            "embed" to frame.says(view.requestId, "type" to "opened"),
        )
        return ServerResponse.status(status)
            .header(HttpHeaders.SET_COOKIE, sessionCookie(view.requestId, view.session, frame).toString())
            .header(CONTENT_SECURITY_POLICY, frame.contentSecurityPolicy(view.returnUrl?.let(Origins::of)))
            .headers(::privatePage)
            .render("forms/form", model)
    }

    private fun closed(request: ServerRequest, view: InteractiveFormView.Closed, frame: FormFrame): ServerResponse {
        request.answerIn(view.pageLocale)
        return ServerResponse.ok()
            .header(CONTENT_SECURITY_POLICY, frame.contentSecurityPolicy())
            .headers(::privatePage)
            .render(
                "forms/closed",
                mapOf(
                    "outcome" to view.outcome.name,
                    "returnUrl" to view.returnUrl,
                    "backInWholeWindow" to (frame.framed && !frame.mayLoad(view.returnUrl)),
                    "embed" to frame.says(view.requestId, "type" to "closed", "outcome" to view.outcome.name.lowercase()),
                ),
            )
    }

    /** One page for every way a link or session can fail, so nothing tells which forms exist. */
    private fun gone(): ServerResponse {
        log.debug("Interactive form request refused: no live session on an existing form")
        return ServerResponse.status(HttpStatus.NOT_FOUND).headers(::privatePage).render("forms/gone", emptyMap<String, Any>())
    }

    /**
     * [gone], for a post from the form's own page: the guard proves the person had it open, so the page
     * around it may still show the answer and is told, where a browser would otherwise show an empty
     * frame. The form expired, or ended elsewhere; else the session ran out while the person was away,
     * and a fresh link opens the form again.
     */
    private fun goneFromPage(request: ServerRequest): ServerResponse {
        val requestId = request.requestIdOrNull() ?: return gone()
        val frame = request.frame(requestId, request.param("guard").orElse(""))
        if (!frame.framed) return gone()
        GetEndedForm(requestId, request.param("guard").orElse("")).query()?.let { return closed(request, it, frame) }
        return ServerResponse.status(HttpStatus.NOT_FOUND)
            .header(CONTENT_SECURITY_POLICY, frame.contentSecurityPolicy())
            .headers(::privatePage)
            .render("forms/gone", mapOf("embed" to frame.says(requestId, "type" to "closed", "outcome" to SESSION_ENDED)))
    }

    /**
     * After submitting or cancelling: back to the caller, or to the page that says how the form ended.
     * In a frame always the latter, which tells the page around it: the caller's own page would
     * otherwise load inside itself. Except for this installation's own UI, when that is what the form
     * was opened from in the frame ([FormFrame.mayLoad]).
     */
    private fun leave(frame: FormFrame, requestId: GenerationRequestKey, redirectUrl: String?): ServerResponse {
        val target = redirectUrl?.takeIf { !frame.framed || frame.mayLoad(it) }
        return seeOther(target ?: "/forms/${requestId.value}")
    }

    /**
     * What [answer] gives; in a frame, a page that says so when it fails. The error page every other
     * failure ends on is not one the page around the form may show, so the person would be left with an
     * empty frame. Trying again shows the form, or how it ended after all. In the form's language, unless
     * reading that fails too.
     */
    private fun answering(request: ServerRequest, frame: FormFrame, requestId: GenerationRequestKey, session: String, answer: () -> ServerResponse): ServerResponse = try {
        answer()
    } catch (e: RuntimeException) {
        if (!frame.framed) throw e
        // The input is wrong then, not the server. PostgreSQL quotes the JSON it refuses, which is what the
        // person typed, so that error is not logged (as in UiExceptionFilter).
        val notStorable = generateSequence<Throwable>(e) { it.cause }.any { it is SQLException && it.sqlState == "22P05" }
        if (notStorable) {
            log.warn("Interactive form refused in a frame request={} reason=\"JSON the database cannot store (SQLSTATE 22P05)\"", requestId)
        } else {
            log.error("Interactive form could not be answered in a frame request={} exception={}", requestId, e::class.simpleName, e)
        }
        runCatching { GetInteractiveForm(requestId, session).query() }.getOrNull()?.let { request.answerIn(it.pageLocale) }
        ServerResponse.status(if (notStorable) HttpStatus.BAD_REQUEST else HttpStatus.INTERNAL_SERVER_ERROR)
            .header(CONTENT_SECURITY_POLICY, frame.contentSecurityPolicy())
            .headers(::privatePage)
            .render("forms/failed", mapOf("requestId" to requestId.value.toString(), "notStorable" to notStorable))
    }

    /**
     * Who may show [requestId]'s form in a frame, and whether this request is for one. [proof] is the
     * person's session, or the guard of the form's page. The installation's own embedding setting
     * (ADR 0015, for the demo) opens the form along with the rest of the UI.
     */
    private fun ServerRequest.frame(requestId: GenerationRequestKey, proof: String): FormFrame {
        val installation = if (embeddingProperties.enabled) embeddingProperties.allowedParentOrigins else emptyList()
        val application = GetFormEmbedOrigins(requestId, proof).query()
        val origins = (installation + application).distinct()
        return FormFrame(
            origins,
            framed = origins.isNotEmpty() && headers().firstHeader("Sec-Fetch-Dest") in FRAMES,
            uiToo = installation.mapNotNull(Origins::normalise).containsAll(application),
        )
    }

    /**
     * Whether the form is shown in a frame: one of [origins]' pages may, and the browser says it is
     * ([framed]). [uiToo]: each of them may show the signed-in UI as well. A browser does not say
     * which of them is around the form, so one that may not is enough to keep the UI out of the frame.
     */
    private inner class FormFrame(val origins: List<String>, val framed: Boolean, private val uiToo: Boolean) {
        /** Whether [returnUrl] can load in the frame: a page of this installation's own UI, when that may be framed as a whole (ADR 0015). */
        fun mayLoad(returnUrl: String?): Boolean = uiToo && returnUrl != null && Origins.of(returnUrl) == properties.ownOrigin

        fun contentSecurityPolicy(returnOrigin: String? = null): String = formsContentSecurityPolicy(embeddingProperties, returnOrigin, origins)

        /** What the page tells the page around it, and whom it may tell; null when it is not in a frame. */
        fun says(requestId: GenerationRequestKey, vararg message: Pair<String, String>): String? = if (!framed) {
            null
        } else {
            scriptJson(mapOf("origins" to origins.mapNotNull(Origins::normalise), "message" to mapOf("source" to "epistola-form", *message, "requestId" to requestId.value.toString())))
        }
    }

    private fun seeOther(location: String): ServerResponse = ServerResponse.status(HttpStatus.SEE_OTHER)
        .location(URI.create(location))
        .headers(::privatePage)
        .build()

    /**
     * [value] as JSON the page can hold inside `<script type="application/json">` unescaped: `<`, `>`
     * and `&` written as `\u003c`, `\u003e` and `\u0026`, which still parse as the same text. Strings
     * in it come from the contract's author and the caller (a validator repeats an unknown data key in
     * its message), and a `</script>` among them would otherwise end the element and add markup to a
     * page served without signing in.
     */
    private fun scriptJson(value: Any): String = objectMapper.writeValueAsString(value)
        .replace("<", "\\u003c")
        .replace(">", "\\u003e")
        .replace("&", "\\u0026")

    private fun definitionJson(definition: FormDefinition): Map<String, Any?> = when (definition) {
        is FormDefinition.Generated -> mapOf("kind" to definition.kind, "schema" to definition.schema)
    }

    /**
     * The analysis as the page marks fields: a JSON Pointer, a message and a kind for each problem.
     * The page holds back a `missing` field's mark until the person has been there or tried to
     * submit; an `invalid` value the caller sent shows at once.
     */
    private fun problems(analysis: TemplateDataAnalysis): List<Map<String, String>> = analysis.missingFields.filter { it.required }.map { it.path }.let(::stillMissing) +
        analysis.invalidFields.map { mapOf("path" to it.path, "message" to it.message, "kind" to "invalid") }

    private fun sessionCookie(requestId: GenerationRequestKey, session: FormSession, frame: FormFrame): ResponseCookie {
        // In a frame on another site a browser sends only a cookie that says None, and keeps it at all
        // only when it is Secure. Partitioned: one for each site around the form, also where other
        // third-party cookies are blocked. On http://localhost the form works in a frame on localhost.
        val https = properties.publicBaseUrl?.startsWith("https://") == true
        val acrossSites = frame.framed && https
        return ResponseCookie.from(SESSION_COOKIE, session.token)
            .path("/forms/${requestId.value}")
            .httpOnly(true)
            .secure(https)
            // Lax: sent when the person arrives from the caller's page (a top-level GET), never on a
            // post another site makes.
            .sameSite(if (acrossSites) "None" else "Lax")
            .partitioned(acrossSites)
            .maxAge(Duration.between(EpistolaClock.offsetDateTime(), session.expiresAt).coerceAtLeast(Duration.ZERO))
            .build()
    }

    private fun ServerRequest.requestIdOrNull(): GenerationRequestKey? = runCatching { GenerationRequestKey.of(UUID.fromString(pathVariable("requestId"))) }.getOrNull()

    /** The live session among the form's cookies: a form opened both as a page and in a frame has two. */
    private fun ServerRequest.session(requestId: GenerationRequestKey): String? = cookies()[SESSION_COOKIE]?.map { it.value }?.firstOrNull { links.isSession(requestId, it) }

    /**
     * The session of a post, unless the browser says another site or host made it: the form's own page
     * is always the same origin. What `SameSite=Lax` does for a form that is a page of its own.
     */
    private fun ServerRequest.postSession(requestId: GenerationRequestKey): String? = session(requestId).takeUnless { headers().firstHeader("Sec-Fetch-Site") in ELSEWHERE }

    /** The request id and session of a form post, when it carries the guard the page rendered. */
    private fun ServerRequest.guardedSession(): Pair<GenerationRequestKey, String>? {
        val requestId = requestIdOrNull() ?: return null
        val session = postSession(requestId) ?: return null
        val guard = param("guard").orElse(null) ?: return null
        return if (links.isFormGuard(requestId, guard)) requestId to session else null
    }

    /** The page answering this request speaks [pageLocale], the form's language, whatever the browser asks for. */
    private fun ServerRequest.answerIn(pageLocale: String) {
        servletRequest().setAttribute(UiLocaleResolver.EXPLICIT_ATTRIBUTE, Locale.forLanguageTag(pageLocale))
    }

    private fun readData(json: ByteArray): ObjectNode? = runCatching { objectMapper.readValue(json, ObjectNode::class.java) }.getOrNull()

    private fun unreadable(): ServerResponse = ServerResponse.badRequest().headers(::privatePage).build()

    companion object {
        const val SESSION_COOKIE = "epistola_form"
        const val AUTH_CODE = "authCode"
        const val GUARD_HEADER = "X-Form-Guard"

        /** The outcome a page around the form is told when the person's session is over, and the form may still be open. */
        const val SESSION_ENDED = "session-ended"
        val FRAMES = setOf("iframe", "frame")
        val ELSEWHERE = setOf("cross-site", "same-site")

        /** No referrer leaves the page (links on it must not learn its URL), and nothing of it is cached. */
        private const val CONTENT_SECURITY_POLICY = "Content-Security-Policy"

        fun privatePage(headers: HttpHeaders) {
            headers.set("Referrer-Policy", "no-referrer")
            headers.setCacheControl("no-store")
        }
    }
}
