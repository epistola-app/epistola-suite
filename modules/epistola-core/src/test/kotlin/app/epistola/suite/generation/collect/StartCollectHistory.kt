// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation.collect

import app.epistola.suite.common.ids.TenantKey
import org.jdbi.v3.core.Jdbi

/**
 * What the upgrade that starts to remember deliveries (#1610) does for [tenant], with the migration's
 * own statement: nothing its nodes were given so far is known.
 */
fun Jdbi.startCollectHistory(tenant: TenantKey) {
    val migration = requireNotNull(object {}.javaClass.getResource("/db/migration/core/V20261230160208__core_collect_unacknowledged_batches.sql")).readText()
    val startHistory = migration.split(";").single { "FROM tenants t CROSS JOIN" in it }
    useHandle<Exception> {
        it.execute("UPDATE consumer_node_assignments SET unacknowledged_partitions = NULL, unacknowledged_up_to = NULL, forgotten_up_to = NULL WHERE tenant_key = ?", tenant)
        it.execute("$startHistory WHERE t.id = ?", tenant)
    }
}
