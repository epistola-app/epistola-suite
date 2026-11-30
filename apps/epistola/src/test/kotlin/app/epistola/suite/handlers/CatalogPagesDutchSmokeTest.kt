// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.mediator.execute
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The catalog pages in Dutch (ADR 0057): the list and its dialogs. */
class CatalogPagesDutchSmokeTest : DutchSmokeSupport() {

    private fun tenantWithCatalog(): String {
        val tenant = createTenant("Catalogs NL")
        withMediator { CreateCatalog(tenant.id, CatalogKey.of("letters"), "Letters").execute() }
        return tenant.id.value
    }

    @Test
    fun `the catalog list and its dialogs are Dutch`() {
        val tenant = tenantWithCatalog()
        val cookie = dutchSession()
        val htmx = mapOf("Cookie" to cookie, "HX-Request" to "true")

        val list = dutchPage("/tenants/$tenant/catalogs", cookie)
        assertThat(list).contains("Tabel met catalogs", "Nieuwe catalog", "Exporteren", "Publiceren…", "Meer catalogacties")
            .doesNotContain("Catalogs table", "New catalog", "More catalog actions")
        assertNoKeysOrMarkers(list)

        val newCatalog = page("/tenants/$tenant/catalogs/new", htmx)
        assertThat(newCatalog).contains("Catalog-ID", "Naamruimte", "Aanmaken").doesNotContain(">Catalog ID<", ">Namespace<")
        assertNoKeysOrMarkers(newCatalog)

        val import = page("/tenants/$tenant/catalogs/import", htmx)
        assertThat(import).contains("ZIP-bestand", "Importeren").doesNotContain("ZIP file")
        assertNoKeysOrMarkers(import)

        val subscribe = page("/tenants/$tenant/catalogs/subscribe", htmx)
        assertThat(subscribe).contains("Catalog-URL", "Authenticatie", "Abonneren op catalog").doesNotContain("Catalog URL", "Authentication")
        assertNoKeysOrMarkers(subscribe)

        val registry = page("/tenants/$tenant/catalogs/registry", htmx)
        assertThat(registry).contains("Een release ophalen uit een registry").doesNotContain("Get a release from a registry")
        assertNoKeysOrMarkers(registry)
    }

    @Test
    fun `a catalog's own pages are Dutch`() {
        val tenant = tenantWithCatalog()
        val cookie = dutchSession()
        val base = "/tenants/$tenant/catalogs/letters"

        val browse = dutchPage("$base/browse", cookie)
        assertThat(browse).contains("Omgevingen", "Gepubliceerde releases", "Parallel werk").doesNotContain(">Environments<", "Published releases")
        assertNoKeysOrMarkers(browse)

        val dependencies = dutchPage("$base/dependencies", cookie)
        assertThat(dependencies).contains("Afhankelijkheden", "Hangt af van").doesNotContain(">Depends on<")
        assertNoKeysOrMarkers(dependencies)

        val graph = dutchPage("/tenants/$tenant/catalogs/graph", cookie)
        assertThat(graph).contains("Catalogafhankelijkheden").doesNotContain("Catalog dependencies")
        assertNoKeysOrMarkers(graph)
    }
}
