// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.DutchSmokeSupport
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.PublishCatalogs
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The pages around a catalog's releases in Dutch (ADR 0055): drafts, publishing, a release, metadata and organising (the merge dialog needs a draft behind a release, which the merge handler test builds). */
class CatalogReleasePagesDutchSmokeTest : DutchSmokeSupport() {

    private lateinit var tenant: String

    private fun tenantWithRelease(): String {
        val created = createTenant("Releases NL")
        withMediator {
            CreateCatalog(created.id, CatalogKey.of("letters"), "Letters").execute()
            PublishCatalogs(created.id, listOf(testCatalog(created.id, CatalogKey.of("letters"))), markReady = true).execute()
        }
        tenant = created.id.value
        return tenant
    }

    private val htmx get() = mapOf("HX-Request" to "true")

    @Test
    fun `the drafts pages are Dutch`() {
        tenantWithRelease()
        val cookie = dutchSession()
        val headers = mapOf("Cookie" to cookie) + htmx

        val draft = dutchPage("/tenants/$tenant/catalogs/letters/draft", cookie)
        assertThat(draft).doesNotContain("Changed in this work", "Discard all changes")
        assertNoKeysOrMarkers(draft)

        val create = page("/tenants/$tenant/catalogs/letters/drafts/new", headers)
        assertThat(create).contains("Beginnen vanuit", "Starten").doesNotContain("Start from", ">Start<")
        assertNoKeysOrMarkers(create)
    }

    @Test
    fun `the publish page and a release are Dutch`() {
        tenantWithRelease()
        val cookie = dutchSession()

        val publish = dutchPage("/tenants/$tenant/catalogs/publish", cookie)
        assertThat(publish).doesNotContain("Catalogs to publish", "Publish ticked catalogs", "Back to catalogs")
        assertNoKeysOrMarkers(publish)

        val release = dutchPage("/tenants/$tenant/catalogs/letters/releases/1.0.0", cookie)
        assertThat(release).contains("Zoals gepubliceerd", "Vingerafdruk van de inhoud")
            .doesNotContain("As published", "Content fingerprint", "Delete this version")
        assertNoKeysOrMarkers(release)
    }

    @Test
    fun `the metadata and organise pages are Dutch`() {
        tenantWithRelease()
        val cookie = dutchSession()
        val headers = mapOf("Cookie" to cookie) + htmx

        val metadata = page("/tenants/$tenant/catalogs/letters/metadata", headers)
        assertThat(metadata).contains("Wijzigingen opslaan").doesNotContain("Save changes", "Release policy")
        assertNoKeysOrMarkers(metadata)

        val organise = dutchPage("/tenants/$tenant/catalogs/organise", cookie)
        assertThat(organise).doesNotContain("Create a shared catalog", "Loading resources")
        assertNoKeysOrMarkers(organise)

        val move = dutchPage("/tenants/$tenant/catalogs/organise/move?resource=template/letters/x", cookie)
        assertThat(move).doesNotContain("Loading resource…")
        assertNoKeysOrMarkers(move)
    }
}
