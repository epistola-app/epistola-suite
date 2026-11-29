// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.quality

import app.epistola.suite.DutchSmokeSupport
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.quality.commands.RecordManualFinding
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.CreateVariant
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.default
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Each quality page, rendered for a Dutch session (ADR 0055): the page is Dutch, shows no message key and
 * no untranslated marker, and none of its English texts. The English wording is covered by
 * [QualityHandlerHtmxTest], which runs in English.
 */
class QualityDutchSmokeTest : DutchSmokeSupport() {

    private data class Scenario(val tenant: TenantKey, val catalog: String, val template: String, val finding: String)

    private fun scenario(): Scenario {
        val tenant = createTenant("Quality NL")
        return withMediator {
            SaveFeatureToggle(TenantKey.of(tenant.id.value), KnownFeatures.QUALITY, enabled = true).execute()
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(TenantId(tenant.id)))
            CreateDocumentTemplate(id = templateId, name = "Invoice", catalogVersion = null).execute()
            val variantId = VariantId(TestIdHelpers.nextVariantId(), templateId)
            CreateVariant(id = variantId, title = "Default", description = null, catalogVersion = null).execute()
            val subject = QualitySubject.of(variantId)
            val key = RecordManualFinding(subject, "De tekst is leeg").execute()
            Scenario(subject.tenantKey, subject.catalogKey.value, subject.templateKey.value, key.value.toString())
        }
    }

    @Test
    fun `the report is Dutch, chrome included`() {
        val s = scenario()
        val page = dutchPage("/tenants/${s.tenant.value}/catalogs/${s.catalog}/quality", dutchSession())

        assertThat(page).contains("""lang="nl"""", "<title>Kwaliteit - Epistola</title>", "Bevinding melden", "Alle statussen", "Alle ernstniveaus", "Alle bronnen", "Alle templates", "Berichten zoeken")
            .contains("Ernst", "Bericht", "Regel", "Bron", "Laatst gezien", "Handmatig gemeld", "Instellingen", "Open")
            // The chrome around it: the catalog's side nav and the bar.
            .contains("Overzicht", "Kwaliteit", "Afbeeldingen", "Codelijsten", "Afhankelijkheden", "Alle catalogs")
            .contains("Profiel", "Van tenant wisselen", "API-documentatie", "Uitloggen", "Taal", "Nederlands", "Wijzigingslog")
            .doesNotContain("Log out", "Switch tenant", "Your account")
            .doesNotContain("Raise a finding", "All statuses", "All severities", "Last seen", "Search messages", "Raised by hand")
        assertNoKeysOrMarkers(page)
    }

    @Test
    fun `the finding is Dutch`() {
        val s = scenario()
        val page = dutchPage("/tenants/${s.tenant.value}/catalogs/${s.catalog}/quality/${s.finding}", dutchSession())

        assertThat(page).contains("Onderwerp", "Eerst gezien", "Laatst gezien", "Afhandeling", "Discussie", "Nog geen opmerkingen.", "Markeren als opgelost", "Negeren met een reden", "Deze bevinding negeren", "Reden", "Opmerking plaatsen", "Openen in de editor", "Template bekijken", "Handmatig gemeld", "Waarschuwing", "Annuleren")
            .doesNotContain("Subject", "Disposition", "Discussion", "Mark resolved", "Ignore with a reason", "No comments yet", "Open in editor", "View template", "Raised by hand")
        assertNoKeysOrMarkers(page)
    }

    @Test
    fun `the form for raising a finding is Dutch`() {
        val s = scenario()
        // A dialog fragment: only an HTMX request gets it, a plain one gets the page.
        val page = page("/tenants/${s.tenant.value}/quality/manual-form?catalog=${s.catalog}", mapOf("Cookie" to dutchSession(), "HX-Request" to "true"))

        assertThat(page).contains("Bevinding melden", "Voor wat een controle niet kan zien", "Kies...", "Kies eerst een template...", "Ernst", "Wat is er mis?", "Beschrijf het probleem...", "Annuleren", "Sluiten")
            .doesNotContain("Raise a finding", "What is wrong", "Choose a template first", "Describe the problem")
        assertNoKeysOrMarkers(page)
    }

    @Test
    fun `the settings page is Dutch`() {
        val s = scenario()
        val page = dutchPage("/tenants/${s.tenant.value}/quality/settings", dutchSession())

        assertThat(page).contains("Kwaliteitsinstellingen", "Welke systemen de taal van de templates in deze tenant controleren", "Draait ")
            .doesNotContain("Quality settings", "Which systems check", "Runs ", "Text stays in this application")
        assertNoKeysOrMarkers(page)
    }

    @Test
    fun `the same pages are English in English`() {
        val s = scenario()
        val page = englishPage("/tenants/${s.tenant.value}/catalogs/${s.catalog}/quality")

        assertThat(page).contains("""lang="en"""", "Raise a finding", "All statuses", "Last seen").doesNotContain("Bevinding melden")
        assertNoKeysOrMarkers(page)
    }
}
