// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Instant
import java.util.Date

/**
 * An OpenID Connect provider as far as the suite needs one to start and to check a bearer token: its
 * discovery document and its key set. It signs access tokens; it signs nobody in.
 */
class StubIdentityProvider : AutoCloseable {
    private val key: RSAKey = RSAKeyGenerator(2048).keyID("stub").generate()
    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)

    val issuer: String = "http://localhost:${server.address.port}/realms/epistola"

    init {
        serve("/realms/epistola/.well-known/openid-configuration") {
            """
            {"issuer": "$issuer", "authorization_endpoint": "$issuer/auth", "token_endpoint": "$issuer/token",
             "userinfo_endpoint": "$issuer/userinfo", "jwks_uri": "$issuer/certs",
             "response_types_supported": ["code"], "subject_types_supported": ["public"],
             "id_token_signing_alg_values_supported": ["RS256"]}
            """.trimIndent()
        }
        serve("/realms/epistola/certs") { JWKSet(key.toPublicJWK()).toString() }
        server.start()
    }

    /** An access token for [audience] carrying [groups], signed by [signedWith] (the provider's own key by default). */
    fun accessToken(groups: List<String>, audience: String, signedWith: RSAKey = key): String = SignedJWT(
        JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(),
        JWTClaimsSet.Builder()
            .issuer(issuer)
            .subject("integration-client")
            .audience(audience)
            .claim("groups", groups)
            // Far ahead rather than relative to now: the decoder reads the machine's clock.
            .expirationTime(Date.from(Instant.parse("2100-01-01T00:00:00Z")))
            .build(),
    ).apply { sign(RSASSASigner(signedWith)) }.serialize()

    override fun close() = server.stop(0)

    private fun serve(path: String, body: () -> String) {
        server.createContext(path) { exchange ->
            val bytes = body().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }
}
