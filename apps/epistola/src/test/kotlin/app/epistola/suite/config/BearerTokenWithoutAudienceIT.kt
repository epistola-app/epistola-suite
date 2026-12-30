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
 * What the Helm chart sets by default: an OIDC registration and an issuer for bearer tokens, and no
 * audience. A realm's tokens cannot be told apart then, so none opens the REST API.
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
class BearerTokenWithoutAudienceIT : IntegrationTestBase() {

    @LocalServerPort
    private var port: Int = 0

    private val http: HttpClient = HttpClient.newHttpClient()

    @Test
    fun `without an audience no token of the realm is accepted, whichever application it is for`() {
        val tenant = createTenant("No audience").id.value
        val groups = listOf("/epistola/tenants/$tenant/content-viewer")

        for (audience in listOf("another-application", "epistola-suite")) {
            assertThat(catalogs(tenant, provider.accessToken(groups, audience)).statusCode()).`as`("a token for $audience").isEqualTo(401)
        }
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
        }

        @JvmStatic
        @AfterAll
        fun stopProvider() = provider.close()
    }
}
