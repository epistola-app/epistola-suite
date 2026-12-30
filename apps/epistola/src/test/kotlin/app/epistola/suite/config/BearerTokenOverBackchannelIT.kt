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
 * An installation with a back-channel URL accepted bearer tokens without an audience before
 * [JwtAudiencePolicy] asked for one, and may depend on it: there they are still checked by issuer.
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
    ],
)
@ActiveProfiles(profiles = ["oidc-it"], inheritProfiles = false)
class BearerTokenOverBackchannelIT : IntegrationTestBase() {

    @LocalServerPort
    private var port: Int = 0

    private val http: HttpClient = HttpClient.newHttpClient()

    @Test
    fun `with a back-channel URL a token is accepted without an audience, as before`() {
        val tenant = createTenant("Back channel").id.value
        val token = provider.accessToken(listOf("/epistola/tenants/$tenant/content-viewer"), audience = "another-application")

        assertThat(catalogs(tenant, token).statusCode()).isEqualTo(200)
    }

    private fun catalogs(tenant: String, token: String): HttpResponse<String> = http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:$port/api/tenants/$tenant/catalogs"))
            .header("Authorization", "Bearer $token")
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
            registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri") { provider.issuer }
            registry.add("epistola.auth.oidc.backchannel-base-url") { provider.issuer.substringBefore("/realms") }
        }

        @JvmStatic
        @AfterAll
        fun stopProvider() = provider.close()
    }
}
