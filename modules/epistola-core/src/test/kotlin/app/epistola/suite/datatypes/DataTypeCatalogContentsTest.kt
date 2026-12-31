// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.suite.catalog.AuthType
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.ExportCatalogZip
import app.epistola.suite.catalog.commands.InstallFromCatalog
import app.epistola.suite.catalog.commands.RegisterCatalog
import app.epistola.suite.catalog.queries.BrowseCatalog
import app.epistola.suite.catalog.queries.ListCatalogsForManagement
import app.epistola.suite.catalog.queries.ResourceStatus
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipInputStream

/** Data types count among what a catalog holds, as every other resource does (#1686). */
class DataTypeCatalogContentsTest : IntegrationTestBase() {
    private val common = CatalogKey.of("common")

    private fun address(catalog: CatalogId) = DataTypeId(DataTypeKey.of("address"), catalog)

    /** Catalog `common` of a new tenant holding data type `address`. */
    private fun catalog(name: String): CatalogId = testCatalog(createTenant(name).id, common).also { catalog ->
        withMediator {
            CreateCatalog(catalog.tenantKey, common, "Common").execute()
            CreateDataType(address(catalog), "Address", description = "Where letters go", schema = mapOf("type" to "object"), catalogVersion = null).execute()
        }
    }

    @Test
    fun `a catalog's contents list its data types`() {
        val catalog = catalog("datatype-contents")

        val listed = withMediator { BrowseCatalog(catalog, catalogVersion = null).query().resources.single() }

        assertThat(listed.type to listed.slug).isEqualTo("dataType" to "address")
        assertThat(listed.name to listed.description).isEqualTo("Address" to "Where letters go")
        assertThat(listed.status).isEqualTo(ResourceStatus.INSTALLED)
    }

    @Test
    fun `an installed catalog has nothing left to install, its data types included`(@TempDir dir: Path) {
        val producer = catalog("datatype-contents-producer")
        val receiver = createTenant("datatype-contents-receiver").id
        withMediator {
            RegisterCatalog(tenantKey = receiver, sourceUrl = publish(dir, ExportCatalogZip(producer, mediator.releaseNext(producer)).execute().zipBytes), authType = AuthType.NONE).execute()
            InstallFromCatalog(testCatalog(receiver, common)).execute()

            val listed = BrowseCatalog(testCatalog(receiver, common), catalogVersion = null).query().resources

            assertThat(listed.map { "${it.type}/${it.slug}" to it.status }).containsExactly("dataType/address" to ResourceStatus.INSTALLED)
        }
    }

    @Test
    fun `an edited data type marks its catalog as having unreleased changes`() {
        val catalog = catalog("datatype-contents-pending")
        fun pending() = ListCatalogsForManagement(catalog.tenantKey).query().single { it.catalog.id == common }.pendingChanges
        withMediator {
            mediator.releaseNext(catalog)
            assertThat(pending()).isFalse()

            UpdateDataType(address(catalog), "Postal address", schema = mapOf("type" to "object"), catalogVersion = null).execute()

            assertThat(pending()).isTrue()
        }
    }

    /** Puts the release [zip] holds at [dir], as the source serves it. */
    private fun publish(dir: Path, zip: ByteArray): String {
        ZipInputStream(ByteArrayInputStream(zip)).use { source ->
            generateSequence { source.nextEntry }.filterNot { it.isDirectory }.forEach { entry ->
                val target = dir.resolve(entry.name)
                Files.createDirectories(target.parent)
                Files.write(target, source.readAllBytes())
            }
        }
        return dir.resolve("catalog.json").toUri().toString()
    }
}
