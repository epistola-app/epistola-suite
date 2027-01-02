// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.forms

import app.epistola.catalog.protocol.TextAlternative
import app.epistola.catalog.protocol.TextPlaceholder
import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.documents.interactive.InteractiveGeneration
import app.epistola.suite.documents.interactive.InteractiveTrigger
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.model.RequestStatus
import app.epistola.suite.documents.queries.GetGenerationJob
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.tenants.commands.SetTenantDefaultLocale
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.default
import app.epistola.suite.testing.publishAndRelease
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.texts.commands.CreateText
import app.epistola.suite.time.EpistolaClock
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import io.micrometer.core.instrument.MeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.util.UUID

/**
 * The public form page (contract ADR 0011, links per epistola-contract#134) over real HTTP, with
 * redirects not followed: redeeming a link into a session cookie and a clean URL, the neutral page for
 * everything that is not a live session, the guard on every post, submit, cancel and preview, and the
 * headers a page reachable without signing in must send.
 */
class InteractiveFormHandlerTest : BaseIntegrationTest() {

    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var meters: MeterRegistry

    private val objectMapper = ObjectMapper()

    private val http: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    private fun json(text: String): ObjectNode = objectMapper.readValue(text, ObjectNode::class.java)

    @Test
    fun `opening a link sets a session cookie for this form only and drops the code from the address bar`() {
        val request = waitingRequest()

        val opened = get(request.interactive!!.url!!.toLocal())

        assertThat(opened.statusCode()).isEqualTo(303)
        assertThat(opened.headers().firstValue("Location")).hasValue("/forms/${request.id.value}")
        val cookie = opened.headers().firstValue("Set-Cookie").orElseThrow()
        assertThat(cookie).startsWith("epistola_form=").contains("Path=/forms/${request.id.value}", "HttpOnly", "SameSite=Lax")
        assertThat(cookie).`as`("public-base-url is https").contains("Secure")
        assertPrivate(opened)
        assertThat(opened.headers().allValues("Set-Cookie")).noneMatch { it.startsWith("JSESSIONID") }
    }

    @Test
    fun `the page names its form module by a versioned address`() {
        val request = waitingRequest()

        val page = get("/forms/${request.id.value}", open(request)).body()

        assertThat(page).containsPattern("data-editor-module-url=\"/editor/data-form-[0-9a-f]{32}\\.js\"")
    }

    @Test
    fun `the page speaks the form's language, matched by language, whatever the browser says`() {
        val dutch = waitingRequest(locale = "nl")
        val dutchPage = get("/forms/${dutch.id.value}", open(dutch), acceptLanguage = "en").body()
        assertThat(dutchPage).contains("Jouw gegevens", "Verzenden", "Nog {0} verplichte velden").doesNotContain(">Submit<", "Your details")

        val regional = waitingRequest(locale = "nl-NL")
        assertThat(get("/forms/${regional.id.value}", open(regional), acceptLanguage = "en").body()).contains("Jouw gegevens")

        val english = waitingRequest(locale = "en")
        val englishPage = get("/forms/${english.id.value}", open(english), acceptLanguage = "nl").body()
        assertThat(englishPage).contains("Your details", ">Submit<").doesNotContain("Jouw gegevens")
    }

    @Test
    fun `a form that names no language speaks the tenant's default, not the browser's`() {
        val inherited = waitingRequest()
        assertThat(get("/forms/${inherited.id.value}", open(inherited), acceptLanguage = "nl").body())
            .`as`("the installation default is English").contains("Your details").doesNotContain("Jouw gegevens")

        val dutchTenant = waitingRequest()
        withMediator { SetTenantDefaultLocale(dutchTenant.tenantKey, "nl-NL").execute() }
        val page = get("/forms/${dutchTenant.id.value}", open(dutchTenant), acceptLanguage = "en").body()
        assertThat(page).contains("Jouw gegevens", "Verzenden")
        assertThat(page).doesNotContain("⟦untranslated", "ep.app.")
    }

    @Test
    fun `a replayed, forged or missing code, or no session, gets the same neutral page`() {
        val request = waitingRequest()
        val link = request.interactive!!.url!!.toLocal()
        get(link)

        for (response in listOf(
            get(link),
            get("/forms/${request.id.value}?authCode=forged.code"),
            get("/forms/${request.id.value}"),
            get("/forms/not-a-uuid"),
            get("/forms/${UUID.randomUUID()}"),
        )) {
            assertThat(response.statusCode()).isEqualTo(404)
            assertThat(response.body()).contains("data-testid=\"form-gone\"")
            assertPrivate(response)
        }
    }

    @Test
    fun `the page shows the caller's texts escaped, the fields' definition and the guard`() {
        val request = waitingRequest(title = "Letter <b>Z-1</b>", instructions = "Fill in the motivation.\nCheck the name.")
        val session = open(request)

        val page = get("/forms/${request.id.value}", session)

        assertThat(page.statusCode()).isEqualTo(200)
        assertThat(page.body()).contains("Letter &lt;b&gt;Z-1&lt;/b&gt;").doesNotContain("<b>Z-1</b>")
        assertThat(page.body()).contains("Fill in the motivation.\nCheck the name.")
        assertThat(page.body()).contains("id=\"form-definition\"", "\"kind\":\"generated\"", "\"motivation\"")
        assertThat(guardOf(page.body())).isNotBlank()
        assertThat(page.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("script-src 'self'", "frame-ancestors 'none'")
        assertPrivate(page)
        assertThat(page.headers().firstValue("Set-Cookie")).`as`("the session is renewed").isPresent()
    }

    @Test
    fun `text that closes a script element stays inside the page's JSON, from the contract and from the caller`() {
        // Unquoted attributes, as an attacker would write them: the JSON escapes quotes, not this.
        val breakout = "</script><meta http-equiv=refresh content=0;url=https://evil.example>"
        val model = objectMapper.createObjectNode().put("type", "object").put("additionalProperties", false).also { schema ->
            schema.putObject("properties").also { properties ->
                properties.putObject("name").put("type", "string").put("description", breakout)
                properties.putObject("motivation").put("type", "string")
            }
            schema.putArray("required").add("name").add("motivation")
        }
        val callerData = objectMapper.createObjectNode().put("name", "Jane").put(breakout, "x")
        val request = waitingRequest(dataModel = model, data = callerData)
        val session = open(request)

        val page = get("/forms/${request.id.value}", session).body()

        assertThat(page).doesNotContain("<meta http-equiv=refresh")
        val definition = json(scriptJson(page, "form-definition"))
        assertThat(definition.at("/schema/properties/name/description").asString()).isEqualTo(breakout)
        val problems = objectMapper.readTree(scriptJson(page, "form-problems"))
        val messages: List<String> = problems.toList().map { it.get("message").asString() }
        assertThat(messages).anyMatch { it.contains(breakout) }
    }

    @Test
    fun `forms on the page may post only to this installation, and on to the form's return address`() {
        fun formAction(response: HttpResponse<String>): String = response.headers().allValues("Content-Security-Policy").single()
            .split(";").map { it.trim() }.single { it.startsWith("form-action ") }

        val returning = waitingRequest(returnUrl = "https://suite.test/back?tab=letters")
        assertThat(formAction(get("/forms/${returning.id.value}", open(returning)))).isEqualTo("form-action 'self' https://suite.test")

        val staying = waitingRequest()
        assertThat(formAction(get("/forms/${staying.id.value}", open(staying)))).isEqualTo("form-action 'self'")
        assertThat(formAction(get("/forms/${UUID.randomUUID()}"))).`as`("the neutral page").isEqualTo("form-action 'self'")
    }

    @Test
    fun `a post without the page's guard does nothing`() {
        val request = waitingRequest()
        val session = open(request)

        val forged = post("/forms/${request.id.value}/submit", session, "guard" to "forged", "data" to """{"name":"Jane","motivation":"Because."}""")

        assertThat(forged.statusCode()).isEqualTo(404)
        assertThat(status(request)).isEqualTo(RequestStatus.AWAITING_INPUT)
    }

    @Test
    fun `invalid data comes back marked, valid data submits and returns the browser to the caller`() {
        val request = waitingRequest(returnUrl = "https://suite.test/back?tab=letters")
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())

        val invalid = post("/forms/${request.id.value}/submit", session, "guard" to guard, "data" to """{"name":"Jane"}""")
        assertThat(invalid.statusCode()).isEqualTo(422)
        assertThat(invalid.body()).contains("data-testid=\"form-problems\"", "/motivation", "Jane")
        assertThat(status(request)).isEqualTo(RequestStatus.AWAITING_INPUT)

        val submitted = post("/forms/${request.id.value}/submit", session, "guard" to guard, "data" to """{"name":"Jane","motivation":"Because."}""")
        assertThat(submitted.statusCode()).isEqualTo(303)
        assertThat(submitted.headers().firstValue("Location"))
            .hasValue("https://suite.test/back?tab=letters&epistolaRequestId=${request.id.value}&epistolaRequestStatus=pending")
        assertThat(status(request)).isEqualTo(RequestStatus.PENDING)

        val after = get("/forms/${request.id.value}", session)
        assertThat(after.body()).contains("data-testid=\"form-closed\"", "data-outcome=\"SUBMITTED\"")
    }

    @Test
    fun `cancelling returns the browser with the cancelled status`() {
        val request = waitingRequest(returnUrl = "https://suite.test/back")
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())

        val cancelled = post("/forms/${request.id.value}/cancel", session, "guard" to guard)

        assertThat(cancelled.statusCode()).isEqualTo(303)
        assertThat(cancelled.headers().firstValue("Location"))
            .hasValue("https://suite.test/back?epistolaRequestId=${request.id.value}&epistolaRequestStatus=cancelled")
        assertThat(status(request)).isEqualTo(RequestStatus.CANCELLED)
    }

    @Test
    fun `the preview renders the job's own template for valid data, says when it marks what is missing, and lists wrong values`() {
        val request = waitingRequest()
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())

        val pdf = postJson("/forms/${request.id.value}/preview", session, guard, """{"name":"Jane","motivation":"Because."}""")
        assertThat(pdf.statusCode()).isEqualTo(200)
        val answer = ObjectMapper().readTree(pdf.body())
        assertThat(answer.path("incomplete").asBoolean()).isFalse()
        assertThat(answer.path("problems").size()).isZero()
        assertThat(String(java.util.Base64.getDecoder().decode(answer.path("pdf").asString()).copyOfRange(0, 5))).isEqualTo("%PDF-")
        assertPrivateBytes(pdf)

        val missing = postJson("/forms/${request.id.value}/preview", session, guard, """{"name":"Jane"}""")
        assertThat(missing.statusCode()).isEqualTo(200)
        val gaps = ObjectMapper().readTree(missing.body())
        assertThat(gaps.path("incomplete").asBoolean()).isTrue()
        assertThat(gaps.path("problems").toList().map { it.path("path").asString() + " " + it.path("kind").asString() }).containsExactly("/motivation missing")
        assertThat(gaps.path("pdf").asString()).isNotEmpty()

        val wrong = postJson("/forms/${request.id.value}/preview", session, guard, """{"name":5}""")
        assertThat(wrong.statusCode()).isEqualTo(422)
        assertThat(ObjectMapper().readTree(wrong.body()).path("problems").toList().map { it.path("path").asString() + " " + it.path("kind").asString() })
            .containsExactly("/name invalid", "/motivation missing")

        val unguarded = postJson("/forms/${request.id.value}/preview", session, "forged", """{"name":"Jane","motivation":"Because."}""")
        assertThat(unguarded.statusCode()).isEqualTo(404)
    }

    @Test
    fun `a preview of data over the size limit is refused, also when the body does not say how long it is`() {
        val request = waitingRequest()
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())
        val preview = "/forms/${request.id.value}/preview"

        val refused = postJson(preview, session, guard, wrongData(OVER_LIMIT))
        assertThat(refused.statusCode()).isEqualTo(413)
        assertPrivateBytes(refused)
        val chunked = HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofString(wrongData(OVER_LIMIT)))
        assertThat(postJson(preview, session, guard, chunked).statusCode()).isEqualTo(413)
        assertThat(postJson(preview, session, guard, wrongData(UNDER_LIMIT)).statusCode()).isEqualTo(422)
    }

    @Test
    fun `submitting data over the size limit is refused, and the form stays open`() {
        val request = waitingRequest()
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())
        val submit = "/forms/${request.id.value}/submit"

        val refused = post(submit, session, "guard" to guard, "data" to wrongData(OVER_LIMIT))
        assertThat(refused.statusCode()).isEqualTo(413)
        assertPrivate(refused)
        assertThat(post(submit, session, "guard" to guard, "data" to wrongData(UNDER_LIMIT)).statusCode()).isEqualTo(422)
        assertThat(status(request)).isEqualTo(RequestStatus.AWAITING_INPUT)
    }

    @Test
    fun `submitting data over the size limit shows the form again, saying why`() {
        val request = waitingRequest()
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())

        val refused = post("/forms/${request.id.value}/submit", session, "guard" to guard, "data" to wrongData(OVER_LIMIT))

        assertThat(refused.body()).isNotBlank().contains("data-testid=\"form-title\"", "data-testid=\"form-problems\"")
    }

    @Test
    fun `a form that was made for the caller's data can be submitted with it`() {
        val request = waitingRequest(data = objectMapper.createObjectNode().put("name", "a".repeat(OVER_LIMIT)))
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())

        val submitted = post("/forms/${request.id.value}/submit", session, "guard" to guard, "data" to """{"name":"${"a".repeat(OVER_LIMIT)}","motivation":"Because."}""")

        assertThat(submitted.statusCode()).isEqualTo(303)
    }

    @Test
    fun `a form already submitted leads to its end, whatever the size of what is sent again`() {
        val request = waitingRequest(data = objectMapper.createObjectNode().put("name", "a".repeat(OVER_LIMIT)))
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())
        val fields = arrayOf("guard" to guard, "data" to """{"name":"${"a".repeat(OVER_LIMIT)}","motivation":"Because."}""")
        assertThat(post("/forms/${request.id.value}/submit", session, *fields).statusCode()).isEqualTo(303)

        val again = post("/forms/${request.id.value}/submit", session, *fields)

        assertThat(again.statusCode()).isEqualTo(303)
        assertThat(again.headers().firstValue("Location")).hasValue("/forms/${request.id.value}")
    }

    @Test
    fun `a preview over the size limit does not have the form's own data checked for it`() {
        val request = waitingRequest()
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())
        fun opened() = meters.find("epistola.mediator.query.duration").tag("query", "GetInteractiveForm").timers().sumOf { it.count() }
        val before = opened()

        assertThat(postJson("/forms/${request.id.value}/preview", session, guard, wrongData(OVER_LIMIT)).statusCode()).isEqualTo(413)

        assertThat(opened()).`as`("times the form was opened, which checks its data, outside the limits").isEqualTo(before)
    }

    @Test
    fun `asking for a field's texts takes no more data than a preview does`() {
        val request = waitingRequest()
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())
        fun ask(size: Int) = postJson("/forms/${request.id.value}/text-options", session, guard, """{"field":"motivation","data":{"motivation":"${"a".repeat(size)}"}}""").statusCode()

        assertThat(ask(OVER_LIMIT)).isEqualTo(413)
        assertThat(ask(10)).`as`("a field without texts").isEqualTo(404)
    }

    @Test
    fun `the page's own way to submit takes any text up to the limit, however much its characters need`() {
        val request = waitingRequest()
        val session = open(request)
        val page = get("/forms/${request.id.value}", session).body()
        assertThat(page).contains("enctype=\"multipart/form-data\"")

        // Encoded as an ordinary form each of these takes three bytes, past what the web server takes.
        val data = """{"name":"Zoë","motivation":"${"%".repeat(UNDER_LIMIT)}"}"""
        val submitted = postMultipart("/forms/${request.id.value}/submit", session, "guard" to guardOf(page), "data" to data)

        assertThat(submitted.statusCode()).isEqualTo(303)
        assertThat(withMediator { GetGenerationJob(request.tenantKey, request.id).query()!!.request.data }).isEqualTo(json(data))
    }

    @Test
    fun `a preview that ran out of time is a preview that could not be had, not data to correct`() {
        val request = waitingRequest(model = SLOW)
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())

        val response = postJson("/forms/${request.id.value}/preview", session, guard, """{"name":"Jane","motivation":"Because."}""")

        // The page holds only what a 200 or a 422 says against the data (interactive-form.js).
        assertThat(response.statusCode()).isEqualTo(503)
        assertPrivateBytes(response)
    }

    /** Data of about [size] bytes that the contract refuses, so its size decides only which refusal it gets. */
    private fun wrongData(size: Int): String = """{"name":5,"motivation":"${"a".repeat(size)}"}"""

    // ---------------------------------------------------------------------------------------------

    private fun assertPrivate(response: HttpResponse<String>) {
        assertThat(response.headers().firstValue("Referrer-Policy")).hasValue("no-referrer")
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store")
    }

    private fun assertPrivateBytes(response: HttpResponse<ByteArray>) {
        assertThat(response.headers().firstValue("Referrer-Policy")).hasValue("no-referrer")
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store")
    }

    /** Redeems [request]'s link as a browser does, and returns the session cookie it set. */
    private fun open(request: DocumentGenerationRequest): String {
        val opened = get(request.interactive!!.url!!.toLocal())
        assertThat(opened.statusCode()).isEqualTo(303)
        return opened.headers().firstValue("Set-Cookie").orElseThrow().substringBefore(';')
    }

    /** The text of the page's `<script type="application/json" id="[id]">`, as the browser's parser ends it. */
    private fun scriptJson(page: String, id: String): String = page.substringAfter("id=\"$id\">").substringBefore("</script>")

    private fun guardOf(page: String): String = Regex("""name="guard" value="([^"]+)"""").find(page)!!.groupValues[1]

    private fun status(request: DocumentGenerationRequest): RequestStatus = withMediator { GetGenerationJob(request.tenantKey, request.id).query()!!.request.status }

    /** The link's path and query, against this test's server (the link names the configured public base URL). */
    private fun String.toLocal(): String = substringAfter("https://suite.test")

    private fun get(path: String, cookie: String? = null, acceptLanguage: String? = null): HttpResponse<String> = http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).GET().apply {
            cookie?.let { header("Cookie", it) }
            acceptLanguage?.let { header("Accept-Language", it) }
        }.build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    private fun post(path: String, cookie: String, vararg fields: Pair<String, String>): HttpResponse<String> = http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .header("Cookie", cookie)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(fields.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }))
            .build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    /** Posts [fields] as a form with `enctype="multipart/form-data"` does. */
    private fun postMultipart(path: String, cookie: String, vararg fields: Pair<String, String>): HttpResponse<String> = http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .header("Cookie", cookie)
            .header("Content-Type", "multipart/form-data; boundary=form-boundary")
            .POST(HttpRequest.BodyPublishers.ofString(fields.joinToString("") { (k, v) -> "--form-boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n" } + "--form-boundary--\r\n"))
            .build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    private fun postJson(path: String, cookie: String, guard: String, body: String): HttpResponse<ByteArray> = postJson(path, cookie, guard, HttpRequest.BodyPublishers.ofString(body))

    private fun postJson(path: String, cookie: String, guard: String, body: HttpRequest.BodyPublisher): HttpResponse<ByteArray> = http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .header("Cookie", cookie)
            .header("Content-Type", "application/json")
            .header("X-Form-Guard", guard)
            .POST(body)
            .build(),
        HttpResponse.BodyHandlers.ofByteArray(),
    )

    @Test
    fun `a field offers its standard texts on the form, in the release the request was bound to`() {
        val decision = json(
            """
            {"type": "object", "properties": {"name": {"type": "string"},
              "decision": {"${'$'}ref": "https://epistola.app/schemas/richtext-block-v2.json",
                "x-epistola-texts": {"sources": [{}]}}},
             "required": ["name"]}
            """.trimIndent(),
        )
        val request = waitingRequest(dataModel = decision, data = json("{}")) { tenant ->
            SaveFeatureToggle(tenant, KnownFeatures.STANDARD_TEXTS, true).execute()
            CreateText(
                TextId(TextKey.of("granted"), CatalogId.default(TenantId(tenant))),
                name = "Granted",
                // Without roles: a blank the person fills in.
                placeholders = listOf(TextPlaceholder("reason", "Reason")),
                alternatives = listOf(
                    TextAlternative(
                        mapOf("system.locale" to "en"),
                        mapOf(
                            "type" to "doc",
                            "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Granted because "), mapOf("type" to "field", "attrs" to mapOf("id" to "reason"))))),
                        ),
                    ),
                ),
                catalogVersion = null,
            ).execute()
        }
        val session = open(request)
        val guard = guardOf(get("/forms/${request.id.value}", session).body())
        fun ask(body: String, withGuard: String = guard) = postJson("/forms/${request.id.value}/text-options", session, withGuard, body)

        val offered = ask("""{"field": "decision", "data": {"name": "Ann"}}""")

        assertThat(offered.statusCode()).isEqualTo(200)
        assertPrivateBytes(offered)
        val answer = json(String(offered.body()))
        assertThat(answer.get("total").asInt()).isEqualTo(1)
        val granted = answer.get("texts")[0]
        assertThat(granted.get("key").asString()).isEqualTo("granted")
        assertThat(granted.get("content").toString()).contains("""{"type":"blank","attrs":{"label":"Reason"}}""")
        assertThat(granted.get("placeholders").toString()).isEqualTo("""[{"id":"reason","label":"Reason","status":"blank","value":null}]""")
        assertThat(granted.get("summary").toString()).isEqualTo("""{"found":0,"missing":0,"blanks":1}""")

        assertThat(ask("""{"field": "name", "data": {}}""").statusCode()).`as`("not rich text").isEqualTo(404)
        assertThat(ask("""{"field": "decision", "data": {}}""", withGuard = "forged").statusCode()).isEqualTo(404)
        assertThat(ask("""{"data": {}}""").statusCode()).isEqualTo(400)

        withMediator { SaveFeatureToggle(request.tenantKey, KnownFeatures.STANDARD_TEXTS, false).execute() }
        assertThat(ask("""{"field": "decision", "data": {}}""").statusCode()).`as`("standard texts off").isEqualTo(404)
    }

    /** A request waiting for input on a released template whose contract requires `name` and `motivation`. */
    private fun waitingRequest(
        title: String? = null,
        instructions: String? = null,
        returnUrl: String? = null,
        dataModel: ObjectNode = json("""{"type": "object", "properties": {"name": {"type": "string"}, "motivation": {"type": "string"}}, "required": ["name", "motivation"]}"""),
        data: ObjectNode = json("""{"name": "Jane"}"""),
        locale: String? = null,
        model: TemplateDocument = TestTemplateBuilder.buildMinimal(name = "Letter"),
        beforeContract: (TenantKey) -> Unit = {},
    ): DocumentGenerationRequest = withMediator {
        val tenant = TenantKey.of("interactiveformhandlert-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenant, "Form Tenant")
        val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), CatalogId.default(TenantId(tenant))))
        CreateDocumentTemplate(variant.templateId, "Letter", catalogVersion = null).execute()
        beforeContract(tenant)
        UpdateDataContract(
            templateId = variant.templateId,
            dataModel = dataModel,
            dataExamples = listOf(DataExample("example-1", "Example 1", json("""{"name": "Ada", "motivation": "An example."}"""))),
            catalogVersion = null,
        ).execute()
        UpdateVariantContent(variant, model, catalogVersion = null).execute()
        mediator.publishAndRelease(variant)
        mediator.releaseNext(variant.templateId.catalogId)
        SaveFeatureToggle(tenant, KnownFeatures.INTERACTIVE_GENERATION, true).execute()
        // The server's request threads run on the system clock, not this test's: the link is issued on
        // the same clock it is checked against, or it would look expired (or not yet valid).
        EpistolaClock.withClock(Clock.systemUTC()) { generate(tenant, variant, title, instructions, returnUrl, data, locale) }
    }

    private fun generate(tenant: TenantKey, variant: VariantId, title: String?, instructions: String?, returnUrl: String?, data: ObjectNode, locale: String?) = withMediator {
        GenerateDocument(
            catalog = testCatalog(tenant, CatalogKey.DEFAULT),
            templateId = variant.templateId.key,
            variantId = variant.key,
            data = data,
            filename = "letter.pdf",
            interactive = InteractiveGeneration(InteractiveTrigger.INCOMPLETE, returnUrl = returnUrl, title = title, instructions = instructions, locale = locale),
        ).execute()
    }

    private companion object {
        /** Either side of the default `epistola.generation.interactive.max-data-size`, 1 MB. */
        const val OVER_LIMIT = 1_100_000
        const val UNDER_LIMIT = 900_000

        /** A condition of a hundred million steps: past the time one expression gets on any machine. */
        val SLOW = TemplateDocument(
            root = "root",
            nodes = mapOf(
                "root" to Node(id = "root", type = "root", slots = listOf("s-root")),
                "c" to Node(id = "c", type = "conditional", slots = listOf("s-c"), props = mapOf("condition" to mapOf("raw" to "\$sum(\$map([1..10000], function(\$i) { \$sum(\$map([1..10000], function(\$j) { \$i * \$j })) })) > 0", "language" to "jsonata"))),
            ),
            slots = mapOf(
                "s-root" to Slot(id = "s-root", nodeId = "root", name = "children", children = listOf("c")),
                "s-c" to Slot(id = "s-c", nodeId = "c", name = "body", children = emptyList()),
            ),
        )
    }
}
