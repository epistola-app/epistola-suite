// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.BaseIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.test.web.server.LocalServerPort
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * The interface language switch (ADR 0057): the choice goes into the session, the login page and the
 * navigation follow it, and a language that is not offered is refused.
 */
class LocaleSwitchHtmxTest : BaseIntegrationTest() {

    @LocalServerPort
    private var port: Int = 0

    /**
     * A plain JDK client: no cookie jar and no redirect following, so each test sees exactly what the
     * server sent and sends only the cookie it names (a shared jar would leak one test's language into the next).
     */
    private val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    private fun send(method: String, path: String, headers: Map<String, String> = emptyMap(), body: String? = null): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body))
        headers.forEach { (k, v) -> builder.header(k, v) }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun switchTo(locale: String, headers: Map<String, String> = emptyMap()): HttpResponse<String> = send(
        "POST",
        "/ui/locale",
        headers + ("Content-Type" to "application/x-www-form-urlencoded"),
        "locale=$locale",
    )

    /** The session cookie a response set, to send with the next request as the browser would. */
    private fun sessionCookie(response: HttpResponse<*>): String = response.headers().allValues("Set-Cookie")
        .first { it.startsWith("sid=") }
        .substringBefore(';')

    private fun get(path: String, cookie: String? = null, acceptLanguage: String? = null): String {
        val headers = buildMap {
            if (cookie != null) put("Cookie", cookie)
            if (acceptLanguage != null) put("Accept-Language", acceptLanguage)
        }
        val response = send("GET", path, headers)
        assertThat(response.statusCode()).isEqualTo(200)
        return response.body()
    }

    @Test
    fun `an HTMX switch writes the session and answers with a full refresh`() {
        val response = switchTo("nl", mapOf("HX-Request" to "true"))

        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(response.headers().firstValue("HX-Refresh")).hasValue("true")
        // Anonymous, on the login page: the session carries the choice.
        val login = get("/login", cookie = sessionCookie(response))
        assertThat(login).contains("""lang="nl"""").contains("Taal").contains("Nederlands")
    }

    @Test
    fun `a plain form post redirects back to where it came from, never off the site`() {
        val back = switchTo("nl", mapOf("Referer" to "http://localhost:$port/login?popup=true"))
        assertThat(back.statusCode()).isEqualTo(303)
        assertThat(back.headers().firstValue("Location")).hasValue("/login?popup=true")

        val foreign = switchTo("nl", mapOf("Referer" to "https://evil.example/phish"))
        assertThat(foreign.headers().firstValue("Location")).hasValue("/")
    }

    @Test
    fun `a language that is not offered is refused and nothing is written`() {
        val response = switchTo("fr")

        assertThat(response.statusCode()).isEqualTo(400)
        assertThat(response.headers().allValues("Set-Cookie").filter { it.startsWith("sid=") }).isEmpty()
    }

    @Test
    fun `the login page offers both languages, English by default`() {
        val login = get("/login")

        assertThat(login).contains("""lang="en"""").contains("""data-testid="language-option-nl"""").contains("""data-testid="language-option-en"""")
        assertThat(login).contains("Language").contains("Nederlands")
    }

    @Test
    fun `the browser's language is followed when nothing was chosen`() {
        assertThat(get("/login", acceptLanguage = "nl-NL,nl;q=0.9,en;q=0.8")).contains("""lang="nl"""")
    }

    @Test
    fun `the navigation renders Dutch labels for a session in Dutch and English otherwise`() {
        val tenant = createTenant("Locale Nav")
        val cookie = sessionCookie(switchTo("nl", mapOf("HX-Request" to "true")))

        val dutch = get("/tenants/${tenant.id.value}/environments", cookie = cookie)
        assertThat(dutch).contains("Documenten", "Instellingen", "Omgevingen").doesNotContain("ep.app.nav").doesNotContain("untranslated")
        assertThat(dutch).contains("""lang="nl"""")

        val english = get("/tenants/${tenant.id.value}/environments")
        assertThat(english).contains("Documents", "Settings", "Environments").doesNotContain("ep.app.nav")
    }
}
