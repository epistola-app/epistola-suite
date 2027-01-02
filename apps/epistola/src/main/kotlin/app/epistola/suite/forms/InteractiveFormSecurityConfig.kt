// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.forms

import app.epistola.suite.config.contentSecurityPolicy
import app.epistola.suite.embedding.EmbeddingProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter

/**
 * The security chain of the interactive generation form, every path under `/forms/`: Suite's one page reachable
 * without signing in (contract ADR 0011). In every profile, so tests run it as production does.
 *
 * - **No login, no server session.** The person has no Epistola account. The authority is the form
 *   session a redeemed link starts, a signed cookie the core commands check; Spring Security does not
 *   create or read an HTTP session here, and never redirects to the login page.
 * - **No Spring CSRF token.** Every post must carry the form guard the page rendered, and a browser
 *   must not say that another site made it. The session cookie is `SameSite=Lax` as well, so another
 *   site's post never carries it, unless the form is shown in a frame (#1746).
 * - The UI's content security policy with `form-action 'self'` ([formsContentSecurityPolicy]),
 *   `Referrer-Policy: no-referrer`, and no framing, except by the pages the form's application allows
 *   ([InteractiveFormHandler] says which) and when embedding is enabled for the whole installation.
 */
@Configuration(proxyBeanMethods = false)
class InteractiveFormSecurityConfig(private val embeddingProperties: EmbeddingProperties) {

    @Bean
    @Order(2)
    fun interactiveFormSecurityFilterChain(http: HttpSecurity): SecurityFilterChain {
        http
            .securityMatcher("/forms/**")
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .requestCache { it.disable() }
            .securityContext { it.disable() }
            .anonymous { it.disable() }
            .csrf { it.disable() }
            .headers { headers ->
                headers.contentSecurityPolicy { it.policyDirectives(formsContentSecurityPolicy(embeddingProperties)) }
                headers.referrerPolicy { it.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER) }
                // Denied as by default, unless the answer's own policy names who may frame it: this header cannot.
                headers.frameOptions { it.disable() }
                headers.addHeaderWriter { _, response ->
                    val policy = response.getHeader(CONTENT_SECURITY_POLICY) ?: formsContentSecurityPolicy(embeddingProperties)
                    if (NO_FRAME_ANCESTORS in policy) response.setHeader("X-Frame-Options", "DENY")
                }
            }
        return http.build()
    }

    private companion object {
        const val CONTENT_SECURITY_POLICY = "Content-Security-Policy"
        const val NO_FRAME_ANCESTORS = "frame-ancestors 'none'"
    }
}

/**
 * The content security policy of the form's pages: the UI's, and forms on them may post only to this
 * installation, so markup that ever got onto a page cannot send what the person types elsewhere. A
 * browser holds the redirect after a post to it as well (Chrome does), so the form page adds the
 * origin of its own return address ([returnOrigin]), where submitting and cancelling send the person.
 * [embedOrigins] are the pages that may show the form in a frame. The form page sets it itself; the
 * chain sets it without either on every other response.
 */
internal fun formsContentSecurityPolicy(embedding: EmbeddingProperties, returnOrigin: String? = null, embedOrigins: List<String> = emptyList()): String {
    val frameAncestors = if (embedOrigins.isEmpty()) embedding.cspFrameAncestors else embedOrigins.joinToString(" ")
    return contentSecurityPolicy(embedding, frameAncestors) + "; form-action 'self'" + (returnOrigin?.let { " $it" } ?: "")
}
