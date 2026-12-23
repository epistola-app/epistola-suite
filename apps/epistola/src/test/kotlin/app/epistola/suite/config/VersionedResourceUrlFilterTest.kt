// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.core.io.Resource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler
import org.springframework.web.servlet.resource.ResourceResolver
import org.springframework.web.servlet.resource.ResourceResolverChain
import org.springframework.web.servlet.resource.ResourceUrlEncodingFilter
import org.springframework.web.servlet.resource.ResourceUrlProvider
import org.springframework.web.servlet.resource.ResourceUrlProviderExposingInterceptor

/**
 * A page links to other pages far more often than to static files, and Spring's filter looks every
 * one of those links up as a file. Only a link under a versioned path is worth the lookup.
 */
@Tag("unit")
class VersionedResourceUrlFilterTest {
    /** Stands for the resource chain: remembers what it was asked, and versions `main.css`. */
    private class RecordingResolver : ResourceResolver {
        val lookedUp = mutableListOf<String>()

        override fun resolveResource(request: HttpServletRequest?, requestPath: String, locations: List<Resource>, chain: ResourceResolverChain): Resource? = null

        override fun resolveUrlPath(resourcePath: String, locations: List<Resource>, chain: ResourceResolverChain): String? {
            lookedUp += resourcePath
            return if (resourcePath == "css/main.css") "css/main-abc123.css" else null
        }
    }

    private val resolver = RecordingResolver()

    /** As Spring Boot maps the static files: one handler for every path. */
    private val urlProvider = ResourceUrlProvider().apply {
        setHandlerMap(
            mapOf("/**" to ResourceHttpRequestHandler().apply { setResourceResolvers(listOf(resolver)) }),
        )
    }

    /** Renders [links] the way a template does, through the response, and returns what came out. */
    private fun render(filter: ResourceUrlEncodingFilter, contextPath: String = "", vararg links: String): List<String> {
        val request = MockHttpServletRequest("GET", "$contextPath/tenants/acme").apply { this.contextPath = contextPath }
        val rendered = mutableListOf<String>()
        filter.doFilter(request, MockHttpServletResponse()) { wrappedRequest, wrappedResponse ->
            wrappedRequest.setAttribute(ResourceUrlProviderExposingInterceptor.RESOURCE_URL_PROVIDER_ATTR, urlProvider)
            links.forEach { rendered += (wrappedResponse as HttpServletResponse).encodeURL(it) }
        }
        return rendered
    }

    private val filter = VersionedResourceUrlFilter(listOf("/css/**", "/js/**"))

    @Test
    fun `a link to a page is not looked up as a static file`() {
        val rendered = render(filter, "", "/tenants/acme/templates", "/tenants/acme/templates?page=2", "/logout")

        assertThat(rendered).containsExactly("/tenants/acme/templates", "/tenants/acme/templates?page=2", "/logout")
        assertThat(resolver.lookedUp).`as`("links looked up as files").isEmpty()
    }

    @Test
    fun `a link to a versioned static file is still rewritten`() {
        val rendered = render(filter, "", "/css/main.css", "/css/main.css?v=1", "/css/main.css#top")

        assertThat(rendered).containsExactly("/css/main-abc123.css", "/css/main-abc123.css?v=1", "/css/main-abc123.css#top")
    }

    @Test
    fun `under a context path the versioned file is still rewritten`() {
        val rendered = render(filter, "/suite", "/suite/css/main.css", "/suite/tenants/acme")

        assertThat(rendered).containsExactly("/suite/css/main-abc123.css", "/suite/tenants/acme")
        assertThat(resolver.lookedUp).containsExactly("css/main.css")
    }

    @Test
    fun `a link with a versioned path anywhere in it is left for Spring to decide`() {
        // Where the application's paths begin is Spring's to know (context path, servlet path, a
        // proxy's prefix). Skipping such a link on a wrong guess would drop a file's version.
        val rendered = render(filter, "", "/behind/a/proxy/css/main.css", "/tenants/acme/js/thing")

        assertThat(rendered).containsExactly("/behind/a/proxy/css/main.css", "/tenants/acme/js/thing")
        assertThat(resolver.lookedUp).containsExactly("behind/a/proxy/css/main.css", "tenants/acme/js/thing")
    }

    @Test
    fun `Spring's own filter looks every link up, which is what this one avoids`() {
        render(ResourceUrlEncodingFilter(), "", "/tenants/acme/templates", "/logout")

        assertThat(resolver.lookedUp).containsExactly("tenants/acme/templates", "logout")
    }
}
