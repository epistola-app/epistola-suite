// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import app.epistola.suite.common.ids.EnvironmentId
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.environments.commands.CreateEnvironment
import app.epistola.suite.mediator.execute
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The operations pages in Dutch (ADR 0055): environments, generation, logs, consumers and the cluster. */
class OperationsDutchSmokeTest : DutchSmokeSupport() {

    @Test
    fun `the environments list, its dialog and an environment are Dutch`() {
        val tenant = createTenant("Environments NL")
        withMediator { CreateEnvironment(id = EnvironmentId(EnvironmentKey.of("staging"), TenantId(tenant.id)), name = "Staging").execute() }
        val cookie = dutchSession()

        val list = dutchPage("/tenants/${tenant.id.value}/environments", cookie)
        assertThat(list).contains("Omgevingen", "Nieuwe omgeving", "Tabel met omgevingen", "Aangemaakt", "Omgevingen zoeken...")
            .doesNotContain("New environment", "Environments table", "Search environments")
        assertNoKeysOrMarkers(list)

        val dialog = page("/tenants/${tenant.id.value}/environments/new", mapOf("Cookie" to cookie, "HX-Request" to "true"))
        assertThat(dialog).contains("Omgevings-ID", "Omgeving aanmaken", "Annuleren").doesNotContain("Create environment")
        assertNoKeysOrMarkers(dialog)

        val detail = dutchPage("/tenants/${tenant.id.value}/environments/staging", cookie)
        assertThat(detail).contains("Geen productie", "Hier is nog niets uitgerold", "Een release uitrollen")
            .doesNotContain("Deploy a release", "Nothing is deployed here yet")
        assertNoKeysOrMarkers(detail)
    }

    @Test
    fun `generation, logs and consumers are Dutch`() {
        val tenant = createTenant("Operations NL")
        val cookie = dutchSession()

        val generation = dutchPage("/tenants/${tenant.id.value}/generation-history", cookie)
        assertThat(generation).contains("Documenten per maand", "Totaal gegenereerd", "In de wachtrij", "Recente taken", "Alle statussen")
            .doesNotContain("Documents per month", "Total generated")
        assertNoKeysOrMarkers(generation)

        val logs = dutchPage("/tenants/${tenant.id.value}/logs", cookie)
        assertThat(logs).contains("Logboek", "Alle niveaus", "Filteren op logger…").doesNotContain("All levels")
        assertNoKeysOrMarkers(logs)

        val consumers = dutchPage("/tenants/${tenant.id.value}/consumers", cookie)
        assertThat(consumers).contains("Verwerkers", "Nog geen verwerkers").doesNotContain("No consumers yet")
        assertNoKeysOrMarkers(consumers)
    }

    @Test
    fun `the cluster page is Dutch`() {
        val cluster = dutchPage("/platform/cluster", dutchSession())

        assertThat(cluster).contains("Bekende nodes", "Geplande taken", "Opgeslagen inhoud", "Nu opruimen")
            .doesNotContain("Known nodes", "Scheduled tasks", "Collect now")
        assertNoKeysOrMarkers(cluster)
    }
}
