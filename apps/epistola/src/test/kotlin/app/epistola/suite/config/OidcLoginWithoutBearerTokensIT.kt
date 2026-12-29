// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.testing.IntegrationTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * An installation that signs people in through OIDC and names no issuer for bearer tokens
 * (`spring.security.oauth2.resourceserver.jwt.*`) has nothing to check one with: it starts, offers the
 * sign-in, and refuses the tokens.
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
        "epistola.auth.oidc.silent-login=false",
    ],
)
@ActiveProfiles(profiles = ["oidc-it"], inheritProfiles = false)
class OidcLoginWithoutBearerTokensIT : IntegrationTestBase() {

    @LocalServerPort
    private var port: Int = 0

    private val http: HttpClient = HttpClient.newHttpClient()

    @Test
    fun `it offers the sign-in and refuses a bearer token`() {
        val login = get("/login")
        assertThat(login.statusCode()).isEqualTo(200)
        assertThat(login.body()).contains("/oauth2/authorization/sso")

        val tenant = createTenant("Login only").id.value
        val token = provider.accessToken(listOf("/epistola/tenants/$tenant/content-viewer"), audience = "epistola-suite")
        assertThat(get("/api/tenants/$tenant/catalogs", token).statusCode()).isEqualTo(401)
    }

    private fun get(path: String, token: String? = null): HttpResponse<String> = http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .GET()
            .build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    companion object {
        private val provider = StubIdentityProvider()

        @JvmStatic
        @DynamicPropertySource
        fun oidc(registry: DynamicPropertyRegistry) {
            registry.add("spring.security.oauth2.client.registration.sso.client-id") { "epistola-suite" }
            registry.add("spring.security.oauth2.client.registration.sso.client-secret") { "stub-secret" }
            registry.add("spring.security.oauth2.client.registration.sso.scope") { "openid,profile,email" }
            registry.add("spring.security.oauth2.client.provider.sso.issuer-uri") { provider.issuer }
        }

        @JvmStatic
        @AfterAll
        fun stopProvider() = provider.close()
    }
}
