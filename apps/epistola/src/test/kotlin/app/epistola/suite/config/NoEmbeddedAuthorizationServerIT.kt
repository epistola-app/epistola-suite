// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import app.epistola.suite.BaseIntegrationTest
import com.nimbusds.jose.jwk.source.JWKSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext

/**
 * The suite signs no tokens: it accepts an identity provider's, and API keys. With Spring's
 * authorization server on the classpath, its auto-configuration still made a token-signing key
 * source at every start, generating a 2048-bit RSA key nothing ever used.
 */
class NoEmbeddedAuthorizationServerIT : BaseIntegrationTest() {
    @Autowired
    private lateinit var applicationContext: ApplicationContext

    @Test
    fun `the application holds no token-signing keys`() {
        assertThat(applicationContext.getBeanNamesForType(JWKSource::class.java))
            .`as`("token-signing key sources")
            .isEmpty()
    }

    @Test
    fun `nothing of an authorization server is configured`() {
        val authorizationServerBeans = applicationContext.beanDefinitionNames.filter { name ->
            applicationContext.getType(name)?.name?.contains(".oauth2.server.authorization.") == true
        }

        assertThat(authorizationServerBeans).isEmpty()
    }
}
