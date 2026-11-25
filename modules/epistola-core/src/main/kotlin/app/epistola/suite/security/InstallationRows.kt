// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.security

/**
 * Who reads the log and audit rows that carry no tenant.
 *
 * Such a row is written by installation-level work: a sign-in before its tenant is known, a worker
 * that serves every tenant, a platform action such as creating a tenant. It may name any tenant and
 * any user, so a tenant's own viewers never see it; only the platform roles that read across
 * tenants do (EPIS-2026-012).
 */
object InstallationRows {
    private val READERS = setOf(PlatformRole.INSTALLATION_ADMINISTRATOR, PlatformRole.PLATFORM_OBSERVER)

    /** Whether the caller bound to this thread may read rows that carry no tenant. */
    fun readableByCurrentCaller(): Boolean = SecurityContext.currentOrNull()?.platformRoles?.any { it in READERS } == true
}
