// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.migration

import app.epistola.suite.testing.TestRuntimeLifecycle
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.sql.DriverManager

/**
 * The upgrade that starts to remember what collector nodes were given (#1610): for the tenants there
 * are, what the previous release gave is not known up to the last result so far.
 */
@Tag("integration")
class UnacknowledgedBatchesMigrationTest {

    @Test
    fun `the history of a tenant from before starts after the last result so far`() {
        val postgres = TestRuntimeLifecycle.postgres()
        val database = "unacknowledged_batches_migration"
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { admin ->
            admin.createStatement().use {
                it.execute("DROP DATABASE IF EXISTS \"$database\"")
                it.execute("CREATE DATABASE \"$database\"")
            }
        }
        val url = postgres.jdbcUrl.replaceFirst(Regex("/[^/?]+(\\?|$)"), "/$database$1")
        fun migrate(target: String) = Flyway.configure()
            .dataSource(url, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .target(target)
            .load()
            .migrate()

        migrate(BEFORE)
        DriverManager.getConnection(url, postgres.username, postgres.password).use { connection ->
            connection.createStatement().use {
                it.execute(
                    """
                    SELECT setval('generation_results_sequence_seq', 5000);
                    INSERT INTO tenants (id, name) VALUES ('from-before', 'From before');
                    """.trimIndent(),
                )
            }
        }
        migrate(ADDED)

        val starts = DriverManager.getConnection(url, postgres.username, postgres.password).use { connection ->
            connection.createStatement().use { st ->
                st.execute("INSERT INTO tenants (id, name) VALUES ('from-after', 'From after')")
                st.executeQuery("SELECT tenant_key, after_sequence FROM collect_history_starts").use { rs ->
                    buildMap { while (rs.next()) put(rs.getString(1), rs.getLong(2)) }
                }
            }
        }
        assertThat(starts).isEqualTo(mapOf("from-before" to 5000L))
    }

    private companion object {
        /** The migration before `core_collect_unacknowledged_batches`, and that one. */
        const val BEFORE = "20261228224029"
        const val ADDED = "20261230160208"
    }
}
