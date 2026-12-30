// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import app.epistola.suite.api.security.ApiKeyAuthenticationFilter
import app.epistola.suite.api.security.ApiPreAuthenticationFilter
import app.epistola.suite.api.security.ClientIdentityFilter
import app.epistola.suite.api.v1.ApiProblemTypes
import app.epistola.suite.api.v1.writeProblemDetail
import app.epistola.suite.apikeys.ApiKeyService
import app.epistola.suite.embedding.EmbeddingProperties
import app.epistola.suite.security.AuthProperties
import app.epistola.suite.security.EpistolaJwtAuthenticationConverter
import app.epistola.suite.security.PopupAwareAuthenticationSuccessHandler
import app.epistola.suite.security.SilentLoginAuthorizationRequestResolver
import app.epistola.suite.security.SsoLoginFailureHandler
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.core.annotation.Order
import org.springframework.http.MediaType
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.web.csrf.CookieCsrfTokenRepository
import org.springframework.security.web.firewall.HttpFirewall
import org.springframework.security.web.firewall.StrictHttpFirewall
import org.springframework.security.web.savedrequest.HttpSessionRequestCache
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher
import tools.jackson.databind.ObjectMapper

/**
 * Spring Security configuration with separate filter chains for API and UI.
 *
 * Authentication methods are determined by which beans are present in the context:
 * - **Form login**: Enabled when a [UserDetailsService] bean exists (e.g., [LocalUserDetailsService])
 * - **OAuth2/OIDC**: Enabled when a [ClientRegistrationRepository] bean exists
 * - **API keys**: Always enabled for /api paths (stateless, no CSRF)
 * - **JWT bearer tokens**: Enabled for /api paths when OAuth2 is configured, a [JwtDecoder] bean
 *   can check them (an issuer for them is configured, or the OIDC backchannel supplies one) and
 *   [JwtAudiencePolicy] accepts them
 *
 * Both UI auth methods can be enabled simultaneously (e.g., `local,keycloak` profiles).
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
class SecurityConfig(
    private val oauth2UserProvisioningService: app.epistola.suite.security.OAuth2UserProvisioningService? = null,
    private val clientRegistrationRepository: ClientRegistrationRepository? = null,
    private val userDetailsService: UserDetailsService? = null,
    private val apiKeyService: ApiKeyService,
    private val apiKeyAuthCache: app.epistola.suite.apikeys.ApiKeyAuthCache,
    private val authProperties: AuthProperties,
    private val embeddingProperties: EmbeddingProperties,
    private val jwtAuthenticationConverter: EpistolaJwtAuthenticationConverter,
    // Absent when OIDC is configured for sign-in only (no `resourceserver.jwt.*`): building the
    // resource server without one fails the boot.
    private val jwtDecoder: JwtDecoder? = null,
    // Present whenever Spring's resource-server support is on the classpath; its audiences decide
    // whether bearer tokens are accepted (JwtAudiencePolicy).
    private val resourceServerProperties: org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties? = null,
    private val meterRegistry: MeterRegistry,
    private val objectMapper: ObjectMapper,
    // Filters that run ahead of the API-key filter, contributed by whatever modules are on the
    // classpath. Empty in the default image; the demo image supplies the shared-secret filter. This
    // class deliberately does not name any of them — that is what lets demo mode be left out of the
    // build entirely.
    private val apiPreAuthenticationFilters: List<ApiPreAuthenticationFilter> = emptyList(),
    // Optional per-user landing page for logins with no saved request. Absent unless something
    // contributes one (today: demo mode).
    private val postLoginTargetResolver: app.epistola.suite.security.PostLoginTargetResolver? = null,
) {
    private val popupAwareAuthenticationSuccessHandler = PopupAwareAuthenticationSuccessHandler(postLoginTargetResolver)

    private val log = org.slf4j.LoggerFactory.getLogger(SecurityConfig::class.java)

    /**
     * Check if OAuth2 is configured (has client registrations).
     */
    private fun hasOAuth2(): Boolean = clientRegistrationRepository != null

    /**
     * Check if form login is available (a UserDetailsService is registered).
     */
    private fun hasFormLogin(): Boolean = userDetailsService != null

    /**
     * Security for the actuator endpoints (health, info, prometheus).
     *
     * All endpoints are permitted without authentication — the production
     * hardening is **network isolation**, not auth: in production the
     * management endpoints move to a separate port (`management.server.port`,
     * see application-prod.yaml) that is kept cluster-internal and never
     * exposed via the Service/Ingress. This is the documented "permit all
     * actuator endpoints" chain (matched via [EndpointRequest.toAnyEndpoint]).
     *
     * Kubernetes probes do NOT depend on this: they hit `/livez` / `/readyz`
     * on the MAIN port (see the UI chain below and add-additional-paths),
     * because a separate management context can be up while the main app is not.
     */
    @Bean
    @Order(0)
    @Profile("!test")
    fun managementSecurityFilterChain(http: HttpSecurity): SecurityFilterChain {
        http
            .securityMatcher(EndpointRequest.toAnyEndpoint())
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .csrf { it.disable() }
        return http.build()
    }

    /**
     * Spring Security's firewall with its defaults, plus the `QUERY` method. The defaults refuse any
     * method but `DELETE`, `GET`, `HEAD`, `OPTIONS`, `PATCH`, `POST` and `PUT` with a 400 before any
     * routing, so a client sending `QUERY` (a safe method HTTP defines for queries with a body) got a
     * refusal rather than the 405 it gets for a method a route does not take. A method HTTP does not
     * define is still refused.
     */
    @Bean
    fun httpFirewall(): HttpFirewall = StrictHttpFirewall().apply {
        setAllowedHttpMethods(listOf("DELETE", "GET", "HEAD", "OPTIONS", "PATCH", "POST", "PUT", "QUERY"))
    }

    /**
     * API security filter chain for paths under /api.
     *
     * Stateless, no CSRF, no form login. CSRF protection is safe to drop only because the chain
     * never authenticates from the browser session; ApiChainIgnoresSessionIT holds it to that.
     * Supports:
     * - API key authentication via Authorization: ApiKey
     * - JWT bearer tokens when OAuth2 is configured with an issuer to check them against and an
     *   audience to hold them to
     */
    @Bean
    @Order(1)
    @Profile("!test")
    fun apiSecurityFilterChain(http: HttpSecurity): SecurityFilterChain {
        val bearerTokensCheckable = hasOAuth2() && jwtDecoder != null
        // Without an audience a token of any application of the realm would do, so none is accepted
        // (JwtAudiencePolicy).
        val jwtResourceServerEnabled = bearerTokensCheckable &&
            JwtAudiencePolicy.acceptsTokens(resourceServerProperties?.jwt?.audiences, authProperties.oidc.backchannelBaseUrl)
        if (bearerTokensCheckable && !jwtResourceServerEnabled) {
            log.info("Bearer tokens refused reason=\"{}\"", JwtAudiencePolicy.REFUSED_NOTICE)
        }
        val apiKeyFilter = ApiKeyAuthenticationFilter(
            apiKeyService = apiKeyService,
            apiKeyAuthCache = apiKeyAuthCache,
            meterRegistry = meterRegistry,
            objectMapper = objectMapper,
            enabled = authProperties.apiKey.enabled,
        )

        http
            .securityMatcher("/api/**")
            .authorizeHttpRequests {
                // /api/ping is intentionally dual-mode per the v0.3 contract: anonymous
                // probes get a basic pong (status + timestamp); authenticated callers
                // additionally receive serverVersion/apiVersion/nodeId/partition info.
                // Permit anonymous through Spring Security; the controller itself
                // decides what payload to return based on whether a principal exists.
                it.requestMatchers(org.springframework.http.HttpMethod.POST, "/api/ping").permitAll()
                it.anyRequest().authenticated()
            }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .csrf { it.disable() }
            // Client-identity validation runs BEFORE auth so v0.3 clients calling
            // /ping or /generation/collect without X-EP-Node-Id get a clean 400
            // rather than a misleading 401. Other paths warn-only.
            .addFilterBefore(ClientIdentityFilter(objectMapper), UsernamePasswordAuthenticationFilter::class.java)
            .addFilterBefore(apiKeyFilter, UsernamePasswordAuthenticationFilter::class.java)
            .exceptionHandling { exceptions ->
                exceptions.authenticationEntryPoint(ApiProblemAuthenticationEntryPoint(objectMapper, jwtResourceServerEnabled))
                exceptions.accessDeniedHandler { request, response, _ ->
                    writeProblemDetail(response, objectMapper, request, ApiProblemTypes.FORBIDDEN, "Access denied")
                }
            }

        // Ahead of the API-key filter, which they hand a validated principal to rather than
        // authenticating themselves (see ApiPreAuthenticationFilter). Registered here, after the
        // addFilterBefore above, because the reference filter's position in the chain is only known
        // once that filter has itself been registered.
        apiPreAuthenticationFilters.forEach { http.addFilterBefore(it, ApiKeyAuthenticationFilter::class.java) }

        if (jwtResourceServerEnabled) {
            // The decoder applies the audience, Spring Boot's from the same property and the
            // backchannel one itself. Over a back channel without one only the issuer is checked,
            // and the boot says so.
            JwtAudiencePolicy.warnIfMissing(resourceServerProperties?.jwt?.audiences, log)
            http.oauth2ResourceServer { oauth2 ->
                oauth2.jwt { jwt ->
                    jwt.jwtAuthenticationConverter(jwtAuthenticationConverter)
                }
            }
        }

        return http.build()
    }

    /**
     * UI security filter chain: everything except /api paths.
     *
     * Session-based, with CSRF protection. Configures form login
     * and/or OAuth2 based on available beans.
     */
    @Bean
    @Order(3)
    @Profile("!test")
    fun uiSecurityFilterChain(http: HttpSecurity): SecurityFilterChain {
        val formLogin = hasFormLogin()
        val oauth2 = hasOAuth2()

        http
            .authorizeHttpRequests { authorize ->
                authorize
                    // /livez + /readyz are the Kubernetes probe paths
                    // add-additional-paths exposes on the MAIN port; they are
                    // root-level (not under /actuator), so the management chain's
                    // EndpointRequest.toAnyEndpoint() matcher does not cover them
                    // and the UI chain must permit them. The actuator endpoints
                    // themselves (/actuator/**) are handled by managementSecurityFilterChain
                    // (@Order(0), permit-all) in every profile — and live on a
                    // separate port in prod — so they never reach this chain.
                    .requestMatchers("/livez", "/readyz").permitAll()
                    .requestMatchers("/login", "/login-popup-success", "/error", "/errors/**").permitAll()
                    // The language switch is on the login page too (ADR 0057).
                    .requestMatchers(org.springframework.http.HttpMethod.POST, "/ui/locale").permitAll()
                    .requestMatchers("/css/**", "/js/**", "/fonts/**", "/images/**", "/design-system/**", "/favicon.ico").permitAll()
                    // The editor's static bundles: code only, no data. The interactive generation form,
                    // reachable without signing in, loads one (InteractiveFormSecurityConfig).
                    .requestMatchers("/editor/**").permitAll()
                // OAuth2 endpoints need to be public when OAuth2 is enabled
                if (oauth2) {
                    authorize.requestMatchers("/oauth2/**").permitAll()
                }
                authorize.anyRequest().authenticated()
            }

        // Configure form login when a UserDetailsService is available
        if (formLogin) {
            http.formLogin { form ->
                form
                    .loginPage("/login")
                    .loginProcessingUrl("/login")
                    .failureUrl("/login?error")
                    .successHandler(popupAwareAuthenticationSuccessHandler)
                    .permitAll()
            }
        }

        // Configure OAuth2 when registrations are available
        if (oauth2 && clientRegistrationRepository != null) {
            http.oauth2Login { oauth2Config ->
                oauth2Config
                    .loginPage("/login")
                    .successHandler(popupAwareAuthenticationSuccessHandler)
                    // Silent sign-in (docs/auth.md): /oauth2/authorization/{id}?silent=true sends
                    // prompt=none, and a provider that declines it lands on the plain login page.
                    .failureHandler(SsoLoginFailureHandler())
                    .authorizationEndpoint { endpoint ->
                        endpoint.authorizationRequestResolver(SilentLoginAuthorizationRequestResolver(clientRegistrationRepository))
                    }
                if (oauth2UserProvisioningService != null) {
                    oauth2Config.userInfoEndpoint { userInfo ->
                        userInfo.userService(oauth2UserProvisioningService)
                        userInfo.oidcUserService(oauth2UserProvisioningService.asOidcUserService())
                    }
                }
            }
        }

        // Only save HTML page navigations in the request cache, never static resources.
        // This prevents login from redirecting to CSS/JS/image URLs.
        val htmlOnly = MediaTypeRequestMatcher(MediaType.TEXT_HTML).apply {
            setIgnoredMediaTypes(setOf(MediaType.ALL))
        }
        http.requestCache { cache ->
            cache.requestCache(HttpSessionRequestCache().apply { setRequestMatcher(htmlOnly) })
        }

        http
            .logout { logout ->
                logout
                    .logoutUrl("/logout")
                    .permitAll()
                if (oauth2 && clientRegistrationRepository != null) {
                    val oidcLogoutHandler = OidcClientInitiatedLogoutSuccessHandler(clientRegistrationRepository)
                    oidcLogoutHandler.setPostLogoutRedirectUri("{baseUrl}/login?logout")
                    // Used when RP-initiated logout is impossible (a form-login user, or a provider
                    // without end_session_endpoint). Without ?logout the login page would try a
                    // silent SSO sign-in and undo the logout.
                    oidcLogoutHandler.setDefaultTargetUrl("/login?logout")
                    logout.logoutSuccessHandler(oidcLogoutHandler)
                } else {
                    logout.logoutSuccessUrl("/login?logout")
                }
            }
            .csrf { csrf ->
                csrf.spa()
                // ADR 0015: embedding-enabled deployments (demo profile only) need the
                // CSRF cookie readable from inside a cross-origin iframe, which requires
                // SameSite=None — browsers drop SameSite=Lax cookies on every request an
                // embedded iframe's own JS makes back to its own origin, "site for
                // cookies" being computed against the *top-level* document. Overriding
                // just the repository (after .spa() has already wired its
                // SpaCsrfTokenRequestHandler) keeps everything else about .spa()'s
                // behavior intact. Every other profile is untouched.
                if (embeddingProperties.cookiesNeedSameSiteNone) {
                    csrf.csrfTokenRepository(
                        CookieCsrfTokenRepository.withHttpOnlyFalse().apply {
                            setCookieCustomizer { it.sameSite("None").secure(true) }
                        },
                    )
                }
            }
            .headers { headers ->
                // ADR 0015: frame-ancestors/X-Frame-Options are relaxed only when
                // epistola.embedding.enabled=true (demo profile) — every other
                // deployment keeps today's 'none'/DENY unchanged. The decisions
                // themselves are pure properties on EmbeddingProperties so they're
                // directly unit-testable (EmbeddingPropertiesTest) without booting a
                // Spring context.
                headers.contentSecurityPolicy { csp ->
                    // ADR 0010: script-src is strictly 'self' — no 'unsafe-inline',
                    // no external origins. Executable inline scripts and on*=
                    // attributes are banned from templates (CspTemplateComplianceTest);
                    // behavior lives in static JS, server data in inert
                    // <script type="application/json"> islands. style-src keeps
                    // 'unsafe-inline' deliberately (Option E of the ADR is deferred).
                    csp.policyDirectives(contentSecurityPolicy(embeddingProperties))
                }
                if (embeddingProperties.disableXFrameOptions) {
                    headers.frameOptions { it.disable() }
                }
            }

        // Every UI error path content-negotiates the same way: structured callers (a request
        // that accepts JSON / problem+json, or an HTMX request) get RFC 9457 problem+json,
        // while HTML navigations keep the login redirect (401) / container error page (403).
        // Without this, Spring Security's defaults render the whitelabel /error page.
        val loginEntryPoint = LoginUrlAuthenticationEntryPoint("/login")
        http.exceptionHandling { exceptions ->
            exceptions.authenticationEntryPoint { request, response, authException ->
                if (wantsProblemDetail(request)) {
                    writeProblemDetail(response, objectMapper, request, ApiProblemTypes.UNAUTHORIZED, "Authentication required")
                } else {
                    loginEntryPoint.commence(request, response, authException)
                }
            }
            exceptions.accessDeniedHandler { request, response, _ ->
                if (wantsProblemDetail(request)) {
                    writeProblemDetail(response, objectMapper, request, ApiProblemTypes.FORBIDDEN, "Access denied")
                } else {
                    response.sendError(HttpServletResponse.SC_FORBIDDEN)
                }
            }
        }

        return http.build()
    }

    // The `test` profile's permit-all chain is not here: it lives in the test-only library
    // (modules/testing, TestSecurityConfiguration), so it is never in the application.
}

/**
 * The UI's content security policy (ADR 0010): `script-src` strictly `'self'`, behaviour in static
 * JS, server data in inert JSON islands. Shared by the UI chain and the interactive form's.
 */
internal fun contentSecurityPolicy(embedding: EmbeddingProperties): String = "default-src 'self'; " +
    "script-src 'self'; " +
    "style-src 'self' 'unsafe-inline'; " +
    "font-src 'self'; " +
    "img-src 'self' data:; " +
    "connect-src 'self'; " +
    "frame-src blob:; " +
    "frame-ancestors ${embedding.cspFrameAncestors}; " +
    "object-src 'none'; " +
    "base-uri 'self'"
