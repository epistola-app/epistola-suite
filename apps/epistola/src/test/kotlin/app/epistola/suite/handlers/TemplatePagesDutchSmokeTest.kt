// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.CreateVariant
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.default
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The template pages in Dutch (ADR 0057): the list, the new dialog, the detail tabs and the generate dialog. */
class TemplatePagesDutchSmokeTest : DutchSmokeSupport() {

    private data class Seeded(val tenant: String, val catalog: String, val template: String)

    private fun seeded(): Seeded {
        val tenant = createTenant("Templates NL")
        val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(TenantId(tenant.id)))
        withMediator {
            CreateDocumentTemplate(id = templateId, name = "Invoice", catalogVersion = null).execute()
            CreateVariant(id = VariantId(TestIdHelpers.nextVariantId(), templateId), title = "Default", description = null, catalogVersion = null).execute()
        }
        return Seeded(tenant.id.value, templateId.catalogKey.value, templateId.key.value)
    }

    @Test
    fun `the template list and its dialog are Dutch`() {
        val s = seeded()
        val cookie = dutchSession()

        val list = dutchPage("/tenants/${s.tenant}/catalogs/${s.catalog}/templates", cookie)
        assertThat(list).contains("Nieuwe template", "Tabel met templates", "Templates zoeken...")
            .doesNotContain("New template", "Templates table", "Search templates")
        assertNoKeysOrMarkers(list)

        val dialog = page("/tenants/${s.tenant}/catalogs/${s.catalog}/templates/new", mapOf("Cookie" to cookie, "HX-Request" to "true"))
        assertThat(dialog).contains("Template-ID", "Template aanmaken", "Annuleren").doesNotContain("Create template")
        assertNoKeysOrMarkers(dialog)
    }

    @Test
    fun `the template detail and its tabs are Dutch`() {
        val s = seeded()
        val cookie = dutchSession()
        val base = "/tenants/${s.tenant}/catalogs/${s.catalog}/templates/${s.template}"

        val variants = dutchPage(base, cookie)
        assertThat(variants).contains("Datacontract", "Instellingen", "Document genereren", "Variant aanmaken").doesNotContain("Generate document", ">Create variant<")
        assertNoKeysOrMarkers(variants)

        val contract = dutchPage("$base/data-contract", cookie)
        assertThat(contract).contains("Begin met de gegevens", "Beschrijf de gegevens").doesNotContain("Start with the data")
        assertNoKeysOrMarkers(contract)

        val settings = dutchPage("$base/settings", cookie)
        assertThat(settings).contains("Standaardthema", "Uitvoerinstellingen", "Gevarenzone", "Template verwijderen").doesNotContain(">Danger zone<", ">Output settings<")
        assertNoKeysOrMarkers(settings)

        val application = dutchPage("$base/application", cookie)
        assertThat(application).contains("Gebruiken vanuit je applicatie", "Verzoek", "API-documentatie").doesNotContain("Use from your application")
        assertNoKeysOrMarkers(application)
    }

    @Test
    fun `the generate dialog is Dutch`() {
        val s = seeded()
        val dialog = page(
            "/tenants/${s.tenant}/catalogs/${s.catalog}/templates/${s.template}/generate",
            mapOf("Cookie" to dutchSession(), "HX-Request" to "true"),
        )

        assertThat(dialog).containsAnyOf("Genereren vanuit", "Deze catalog heeft nog geen release").doesNotContain("Generate from", "This catalog has no release yet")
        assertNoKeysOrMarkers(dialog)
    }
}
