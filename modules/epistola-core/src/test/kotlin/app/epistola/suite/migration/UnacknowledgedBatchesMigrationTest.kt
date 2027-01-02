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
 * The upgrade that starts to remember what collector nodes were given (#1610): what the previous
 * release gave a node is not known, and counts as everything so far from the partitions it has.
 */
@Tag("integration")
class UnacknowledgedBatchesMigrationTest {

    @Test
    fun `a node from before counts as given everything so far from its partitions`() {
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
                    INSERT INTO consumer_node_assignments (tenant_key, consumer_id, node_id, partitions, last_seen_at) VALUES
                        ('acme', 'c', 'has-some', '[0, 5, 63]', NOW()),
                        ('acme', 'c', 'has-none', '[]', NOW());
                    """.trimIndent(),
                )
            }
        }
        migrate(ADDED)

        val nodes = DriverManager.getConnection(url, postgres.username, postgres.password).use { connection ->
            connection.createStatement().use { st ->
                st.executeQuery("SELECT node_id, unacknowledged_partitions::text, unacknowledged_up_to::text FROM consumer_node_assignments").use { rs ->
                    buildMap { while (rs.next()) put(rs.getString(1), rs.getString(2) to rs.getString(3)) }
                }
            }
        }
        val bits = (1L shl 0) or (1L shl 5) or (1L shl 63)
        assertThat(nodes).isEqualTo(mapOf("has-some" to ("{$bits}" to "{5000}"), "has-none" to (null to null)))
    }

    private companion object {
        /** The migration before `core_collect_unacknowledged_batches`, and that one. */
        const val BEFORE = "20261228224029"
        const val ADDED = "20261230160208"
    }
}
