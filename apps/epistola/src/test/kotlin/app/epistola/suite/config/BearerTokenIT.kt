// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.testing.IntegrationTestBase
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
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
 * An identity provider's access token opens the REST API, as `docs/auth.md` ("Production") says for an
 * installation with an OIDC registration and a resource-server issuer, which is what the Helm chart
 * sets. Boots the production chains: the `test` profile's permit-all chain takes any request.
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
        "spring.security.oauth2.resourceserver.jwt.audiences=epistola-suite",
    ],
)
@ActiveProfiles(profiles = ["oidc-it"], inheritProfiles = false)
class BearerTokenIT : IntegrationTestBase() {

    @LocalServerPort
    private var port: Int = 0

    private val http: HttpClient = HttpClient.newHttpClient()

    @Test
    fun `a token of the identity provider reads what its groups allow, and nothing of another tenant`() {
        val tenant = createTenant("Bearer").id.value
        val other = createTenant("Bearer other").id.value
        val token = provider.accessToken(listOf("/epistola/tenants/$tenant/content-viewer"), audience = "epistola-suite")

        assertThat(catalogs(tenant, token).statusCode()).`as`("the token's own tenant").isEqualTo(200)
        assertThat(catalogs(other, token).statusCode()).`as`("another tenant").isEqualTo(403)
    }

    @Test
    fun `a token signed by another key, or issued for another application, is refused`() {
        val tenant = createTenant("Bearer refused").id.value
        val groups = listOf("/epistola/tenants/$tenant/content-viewer")
        val forged = provider.accessToken(groups, audience = "epistola-suite", signedWith = RSAKeyGenerator(2048).generate())
        val foreign = provider.accessToken(groups, audience = "another-application")

        assertThat(catalogs(tenant, forged).statusCode()).`as`("signed by another key").isEqualTo(401)
        val refused = catalogs(tenant, foreign)
        assertThat(refused.statusCode()).`as`("issued for another application").isEqualTo(401)
        assertThat(refused.headers().firstValue("WWW-Authenticate").orElse("")).startsWith("Bearer").contains("invalid_token")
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
