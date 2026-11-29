// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.testing.IntegrationTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.ActiveProfiles
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets

/**
 * The language switch (`POST /ui/locale`, ADR 0055) is reachable signed out, so the only thing that
 * stops another site from posting it is CSRF protection. Every other app test runs the `test`
 * profile, whose permit-all chain has no CSRF at all; this boots the production chains, as
 * [ApiChainIgnoresSessionIT] does, and proves the switch refuses a post without the token, signed
 * out and signed in, and accepts the token its own forms carry.
 */
@SpringBootTest(
    classes = [EpistolaSuiteApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "epistola.demo.enabled=false",
        "epistola.storage.backend=memory",
        "epistola.logs.enabled=false",
        "epistola.catalog.upstream-check.enabled=false",
        "epistola.generation.polling.enabled=false",
        // localauth refuses the passwords it ships with outside local development.
        "LOCAL_AUTH_ADMIN_PASSWORD=it-admin-password",
        "LOCAL_AUTH_USER_PASSWORD=it-user-password",
    ],
)
@ActiveProfiles(profiles = ["localauth"], inheritProfiles = false)
class LocaleSwitchCsrfIT : IntegrationTestBase() {

    @LocalServerPort
    private var port: Int = 0

    private val http: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    @Test
    fun `a signed-out post without the CSRF token is refused and changes nothing`() {
        val refused = postLocale("nl", cookie = null, csrf = null)

        assertThat(refused.statusCode()).isEqualTo(403)
        assertThat(get("/login", cookies(refused)).body()).contains("""<html lang="en"""")
    }

    @Test
    fun `the login page's switch carries the token, and posting it switches the language`() {
        val loginPage = get("/login", cookie = null)
        assertThat(loginPage.statusCode()).isEqualTo(200)
        val token = switchToken(loginPage.body())

        val switched = postLocale("nl", cookies(loginPage), token)

        assertThat(switched.statusCode()).isEqualTo(303)
        val session = listOf(cookies(loginPage), cookies(switched)).filter { it.isNotEmpty() }.joinToString("; ")
        assertThat(get("/login", session).body()).contains("""<html lang="nl"""")
    }

    @Test
    fun `a signed-in session alone cannot switch the language from another site`() {
        val session = signIn()

        // What a cross-site form submits: the victim's cookie, no token.
        val refused = postLocale("nl", session, csrf = null)

        assertThat(refused.statusCode()).isEqualTo(403)
        assertThat(get("/", session).body()).contains("""<html lang="en"""")
    }

    /** The `_csrf` value inside the language switch's own form, which `th:action` fills in. */
    private fun switchToken(html: String): String {
        val form = html.substringAfter("""data-testid="language-switch"""", missingDelimiterValue = "")
            .substringBefore("</form>")
        assertThat(form).describedAs("the login page renders the language switch").isNotEmpty()
        val token = Regex("""name="_csrf"\s+value="([^"]+)"""").find(form)?.groupValues?.get(1)
            ?: Regex("""value="([^"]+)"\s+name="_csrf"""").find(form)?.groupValues?.get(1)
        assertThat(token).describedAs("the switch form carries a CSRF token").isNotNull()
        return token!!
    }

    private fun postLocale(locale: String, cookie: String?, csrf: String?): HttpResponse<String> {
        val form = (listOf("locale" to locale) + listOfNotNull(csrf?.let { "_csrf" to it }))
            .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, StandardCharsets.UTF_8)}" }
        return send(
            HttpRequest.newBuilder(uri("/ui/locale"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .apply { if (!cookie.isNullOrEmpty()) header("Cookie", cookie) }
                .POST(HttpRequest.BodyPublishers.ofString(form)),
        )
    }

    /** Signs in as the `localauth` admin and returns the authenticated session cookie. */
    private fun signIn(): String {
        val loginPage = get("/login", cookie = null)
        val csrf = Regex("""name="_csrf"\s+value="([^"]+)"""").find(loginPage.body())?.groupValues?.get(1)
            ?: Regex("""value="([^"]+)"\s+name="_csrf"""").find(loginPage.body())!!.groupValues[1]
        val form = mapOf("username" to "admin@local", "password" to "it-admin-password", "_csrf" to csrf)
            .entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, StandardCharsets.UTF_8)}" }
        val login = send(
            HttpRequest.newBuilder(uri("/login"))
                .header("Cookie", cookies(loginPage))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)),
        )
        assertThat(login.statusCode()).isEqualTo(302)
        val session = login.headers().allValues("Set-Cookie").map { it.substringBefore(';') }
            .firstOrNull { it.startsWith("sid=") }
        assertThat(session).describedAs("session cookie issued on sign-in").isNotNull()
        return session!!
    }

    private fun get(path: String, cookie: String?): HttpResponse<String> = send(
        HttpRequest.newBuilder(uri(path)).GET().apply { if (!cookie.isNullOrEmpty()) header("Cookie", cookie) },
    )

    private fun send(request: HttpRequest.Builder): HttpResponse<String> = http.send(request.build(), HttpResponse.BodyHandlers.ofString())

    private fun uri(path: String) = URI.create("http://localhost:$port$path")

    private fun cookies(response: HttpResponse<*>): String = response.headers().allValues("Set-Cookie")
        .joinToString("; ") { it.substringBefore(';') }
}
