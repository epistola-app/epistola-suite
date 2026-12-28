// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.sql.DriverManager

/**
 * The test server asks no password. With one, every new connection costs the client 4,096 rounds
 * of SHA-256 (SCRAM), and a test run opens thousands: each Spring context fills a pool of its own,
 * and Flyway and the migration tests connect outside any pool. Nothing a test asserts depends on
 * how the connection was authenticated.
 */
@Tag("integration")
class TestPostgresAuthenticationTest {
    @Test
    fun `a connection to the test server is accepted without the password`() {
        val postgres = TestRuntimeLifecycle.postgres()

        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, "not-the-password").use { connection ->
            assertThat(connection.isValid(5)).isTrue()
        }
    }
}
