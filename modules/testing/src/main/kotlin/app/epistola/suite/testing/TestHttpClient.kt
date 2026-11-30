// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing

import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder
import org.springframework.boot.http.client.HttpClientSettings
import org.springframework.boot.http.client.HttpRedirects
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient
import org.springframework.boot.resttestclient.autoconfigure.RestTestClientBuilderCustomizer
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.http.server.LocalTestWebServer
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpEntity
import org.springframework.http.HttpMethod
import org.springframework.http.ResponseEntity
import org.springframework.test.web.servlet.client.RestTestClient
import org.springframework.web.util.UriBuilderFactory
import java.lang.annotation.Inherited
import java.net.URI

/**
 * HTTP client for tests against the running server, in the request/response shape the tests were
 * written in: `getForEntity`, `postForEntity` and `exchange`, each returning a [ResponseEntity] and
 * never throwing on a 4xx or 5xx.
 *
 * It replaces Spring Boot's `TestRestTemplate`, deprecated in 4.2.0 for removal in 4.4.0, and runs
 * on its successor, [RestTestClient]. The request factory comes from the same Boot
 * [ClientHttpRequestFactoryBuilder] and [HttpClientSettings] beans `TestRestTemplate`'s builder
 * used, so redirect, cookie and timeout behaviour is unchanged, and relative URLs resolve against
 * the local server as before.
 */
class TestHttpClient private constructor(
    private val requestFactoryBuilder: ClientHttpRequestFactoryBuilder<*>,
    private val settings: HttpClientSettings,
    private val uriBuilderFactory: UriBuilderFactory,
    private val customizers: List<RestTestClientBuilderCustomizer>,
) {
    private val client: RestTestClient = RestTestClient
        .bindToServer(requestFactoryBuilder.build(settings))
        .uriBuilderFactory(uriBuilderFactory)
        .also { builder -> customizers.forEach { it.customize(builder) } }
        .build()

    /**
     * The local server's base URI, without a trailing slash. Read on use: the server's port is
     * memoised on first access, and this client is created before the server has one.
     */
    val rootUri: String get() = uriBuilderFactory.expand("").toString()

    /** A copy of this client with the given redirect behaviour. */
    fun withRedirects(redirects: HttpRedirects): TestHttpClient = TestHttpClient(requestFactoryBuilder, settings.withRedirects(redirects), uriBuilderFactory, customizers)

    fun <T : Any> getForEntity(url: String, responseType: Class<T>, vararg uriVariables: Any): ResponseEntity<T> = exchange(url, HttpMethod.GET, null, responseType, *uriVariables)

    fun <T : Any> getForEntity(url: URI, responseType: Class<T>): ResponseEntity<T> = exchange(url, HttpMethod.GET, null, responseType)

    fun <T : Any> postForEntity(url: String, request: Any?, responseType: Class<T>, vararg uriVariables: Any): ResponseEntity<T> = exchange(url, HttpMethod.POST, asEntity(request), responseType, *uriVariables)

    fun <T : Any> postForEntity(url: URI, request: Any?, responseType: Class<T>): ResponseEntity<T> = exchange(url, HttpMethod.POST, asEntity(request), responseType)

    fun <T : Any> exchange(
        url: String,
        method: HttpMethod,
        requestEntity: HttpEntity<*>?,
        responseType: Class<T>,
        vararg uriVariables: Any,
    ): ResponseEntity<T> = send(client.method(method).uri(url, *uriVariables), requestEntity, responseType)

    fun <T : Any> exchange(url: URI, method: HttpMethod, requestEntity: HttpEntity<*>?, responseType: Class<T>): ResponseEntity<T> = send(client.method(method).uri(resolve(url)), requestEntity, responseType)

    private fun <T : Any> send(
        spec: RestTestClient.RequestBodySpec,
        requestEntity: HttpEntity<*>?,
        responseType: Class<T>,
    ): ResponseEntity<T> {
        if (requestEntity != null) spec.headers { it.addAll(requestEntity.headers) }
        val body = requestEntity?.body
        val result = (if (body != null) spec.body(body) else spec).exchange().returnResult(responseType)
        return ResponseEntity(result.responseBody, result.responseHeaders, result.status)
    }

    /** `TestRestTemplate` resolved a root-relative [URI] against the server; so does this. */
    private fun resolve(url: URI): URI = if (url.toString().startsWith("/")) URI.create(rootUri + url) else url

    private fun asEntity(request: Any?): HttpEntity<*>? = when (request) {
        null -> null
        is HttpEntity<*> -> request
        else -> HttpEntity(request)
    }

    /** Registers a [TestHttpClient] bean; see [AutoConfigureTestHttpClient]. */
    @TestConfiguration(proxyBeanMethods = false)
    class Configuration {
        @Bean
        fun testHttpClient(
            requestFactoryBuilder: ObjectProvider<ClientHttpRequestFactoryBuilder<*>>,
            settings: ObjectProvider<HttpClientSettings>,
            customizers: ObjectProvider<RestTestClientBuilderCustomizer>,
            applicationContext: ApplicationContext,
        ): TestHttpClient = TestHttpClient(
            requestFactoryBuilder.getIfAvailable { ClientHttpRequestFactoryBuilder.detect() },
            settings.getIfAvailable { HttpClientSettings.defaults() },
            LocalTestWebServer.obtain(applicationContext).uriBuilderFactory(),
            customizers.orderedStream().toList(),
        )
    }
}

/** Provides a [TestHttpClient] bean bound to the running server, in place of `@AutoConfigureTestRestTemplate`. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Inherited
@AutoConfigureRestTestClient
@Import(TestHttpClient.Configuration::class)
annotation class AutoConfigureTestHttpClient
