// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite

import org.assertj.core.api.Assertions.assertThat
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * What a Dutch smoke test needs (ADR 0057): a session in Dutch, chosen through the language switch, and pages
 * fetched with it. A page in Dutch shows no message key and no untranslated marker, whatever else it says.
 *
 * It uses a plain JDK client, with no cookie jar and no redirect following, so a test sends only the cookie it
 * names; a shared jar would leak one test's language into the next.
 */
abstract class DutchSmokeSupport : BaseIntegrationTest() {

    @LocalServerPort
    private var port: Int = 0

    private val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    protected fun send(method: String, path: String, headers: Map<String, String> = emptyMap(), body: String? = null): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body))
        headers.forEach { (k, v) -> builder.header(k, v) }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    /** A session in Dutch, as the cookie to send with each request. */
    protected fun dutchSession(): String {
        val response = send("POST", "/ui/locale", mapOf("Content-Type" to "application/x-www-form-urlencoded", "HX-Request" to "true"), "locale=nl")
        return response.headers().allValues("Set-Cookie").first { it.startsWith("sid=") }.substringBefore(';')
    }

    /** The page at [path], following redirects by hand so the headers travel with each hop. */
    protected fun page(path: String, headers: Map<String, String>, status: Int = 200): String {
        var at = path
        repeat(4) {
            val response = send("GET", at, headers)
            if (response.statusCode() !in 300..399) {
                assertThat(response.statusCode()).`as`(at).isEqualTo(status)
                return response.body()
            }
            at = URI.create(response.headers().firstValue("Location").orElseThrow()).let { it.rawPath + (it.rawQuery?.let { q -> "?$q" } ?: "") }
        }
        error("Too many redirects from $path")
    }

    protected fun dutchPage(path: String, cookie: String): String = page(path, mapOf("Cookie" to cookie))

    protected fun englishPage(path: String): String = page(path, emptyMap())

    /** No message key and no untranslated marker on the page. */
    protected fun assertNoKeysOrMarkers(page: String) {
        assertThat(page).doesNotContain("⟦untranslated")
        assertThat(KEY_SHOWN.find(page)?.value)
            .`as`("a message key shown on the page")
            .isNull()
    }

    private companion object {
        /** A message key: `ep.` and the name of a bundle found on the classpath (or `label`, `error`), then `.` or `-` and a letter. */
        val KEY_SHOWN: Regex by lazy {
            val bundles = PathMatchingResourcePatternResolver().getResources("classpath*:i18n/*.properties")
                .mapNotNull { it.filename?.removeSuffix(".properties")?.substringBefore('_') }
                .toSet() + setOf("label", "error")
            Regex("""\bep\.(${bundles.joinToString("|") { Regex.escape(it) }})[.-][a-z]""")
        }
    }
}
