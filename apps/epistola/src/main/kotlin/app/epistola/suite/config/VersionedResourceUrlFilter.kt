// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import jakarta.servlet.DispatcherType
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper
import org.springframework.boot.autoconfigure.web.ConditionalOnEnabledResourceChain
import org.springframework.boot.autoconfigure.web.WebProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.util.AntPathMatcher
import org.springframework.web.servlet.resource.ResourceUrlEncodingFilter

/**
 * Rewrites the links to versioned static files (`/css/main.css` to `/css/main-<hash>.css`), and
 * leaves every other link alone.
 *
 * Spring's [ResourceUrlEncodingFilter] asks the resource chain about each link a template renders.
 * The static-file handler is mapped at `/` and everything under it, so a link to a page
 * (`/tenants/acme/templates`) is looked up as a file too: in each static location on the classpath,
 * and again the next time, because a miss is not remembered. A page holds far more links to pages
 * than to files, and those lookups were a tenth of the processor time spent serving pages.
 *
 * Only a link under one of the versioned paths can be rewritten at all, so only those are looked
 * up. The paths are the ones `spring.web.resources.chain.strategy` versions.
 */
class VersionedResourceUrlFilter(versionedPaths: Collection<String>) : ResourceUrlEncodingFilter() {
    private val versionedPaths = versionedPaths.map { it.trim() }.filter { it.isNotEmpty() }
    private val pathMatcher = AntPathMatcher()

    override fun doFilter(request: ServletRequest, response: ServletResponse, chain: FilterChain) {
        if (request !is HttpServletRequest || response !is HttpServletResponse) {
            chain.doFilter(request, response)
            return
        }
        val contextPath = request.contextPath.orEmpty()
        super.doFilter(request, response) { wrappedRequest, rewriting ->
            chain.doFilter(
                wrappedRequest,
                VersionedPathsOnly(rewriting = rewriting as HttpServletResponse, plain = response, contextPath = contextPath),
            )
        }
    }

    private fun isVersioned(url: String, contextPath: String): Boolean {
        if (!url.startsWith(contextPath)) return false
        val path = url.substring(contextPath.length).substringBefore('?').substringBefore('#')
        return versionedPaths.any { pathMatcher.match(it, path) }
    }

    private inner class VersionedPathsOnly(
        rewriting: HttpServletResponse,
        private val plain: HttpServletResponse,
        private val contextPath: String,
    ) : HttpServletResponseWrapper(rewriting) {
        override fun encodeURL(url: String): String = if (isVersioned(url, contextPath)) super.encodeURL(url) else plain.encodeURL(url)
    }
}

/**
 * Registers [VersionedResourceUrlFilter] in place of the filter Spring Boot's Thymeleaf support
 * would add, for the same dispatches.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnEnabledResourceChain
@EnableConfigurationProperties(WebProperties::class)
class VersionedResourceUrlConfiguration {
    @Bean
    fun resourceUrlEncodingFilter(webProperties: WebProperties): FilterRegistrationBean<ResourceUrlEncodingFilter> {
        val strategy = webProperties.resources.chain.strategy
        val paths = buildList {
            if (strategy.content.isEnabled) addAll(strategy.content.paths)
            if (strategy.fixed.isEnabled) addAll(strategy.fixed.paths)
        }
        return FilterRegistrationBean<ResourceUrlEncodingFilter>(VersionedResourceUrlFilter(paths)).apply {
            setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ERROR)
        }
    }
}
