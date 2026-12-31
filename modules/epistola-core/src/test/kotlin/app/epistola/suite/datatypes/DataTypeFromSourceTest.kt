// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.suite.catalog.AuthType
import app.epistola.suite.catalog.RemovedResource
import app.epistola.suite.catalog.commands.CatalogUpgradeConflictException
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeclareCatalogDependency
import app.epistola.suite.catalog.commands.ExportCatalogZip
import app.epistola.suite.catalog.commands.ImportCatalogZip
import app.epistola.suite.catalog.commands.InstallFromCatalog
import app.epistola.suite.catalog.commands.RegisterCatalog
import app.epistola.suite.catalog.commands.UpdateCatalogDependencies
import app.epistola.suite.catalog.commands.UpgradeCatalog
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.releases.ReleaseChannel
import app.epistola.suite.catalog.releases.ReleaseProvenance
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.DeleteDataType
import app.epistola.suite.datatypes.queries.ListDataTypes
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipInputStream

/** A received catalog's data types follow its releases, as its other resources do (#1685). */
class DataTypeFromSourceTest : IntegrationTestBase() {
    private val common = CatalogKey.of("common")
    private val base = CatalogKey.of("base")
    private val upload = ReleaseProvenance(ReleaseChannel.UPLOAD)

    private fun id(catalog: CatalogId, key: String) = DataTypeId(DataTypeKey.of(key), catalog)

    private fun create(catalog: CatalogId, key: String, schema: Map<String, Any?> = mapOf("type" to "object")) = CreateDataType(id(catalog, key), key, schema = schema, catalogVersion = null).execute()

    /** Releases [catalog]'s next version and exports that release. */
    private fun release(catalog: CatalogId): ByteArray = ExportCatalogZip(catalog, mediator.releaseNext(catalog)).execute().zipBytes

    private fun keys(catalog: CatalogId) = ListDataTypes(catalog, catalogVersion = null).query().map { it.key.value }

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

    @Test
    fun `an upgrade removes the data type the new release dropped, and says so`(@TempDir dir: Path) {
        val producer = testCatalog(createTenant("datatype-dropped-producer").id, common)
        val receiver = createTenant("datatype-dropped-receiver").id
        withMediator {
            CreateCatalog(producer.tenantKey, common, "Common").execute()
            create(producer, "address")
            create(producer, "country")
            RegisterCatalog(tenantKey = receiver, sourceUrl = publish(dir, release(producer)), authType = AuthType.NONE).execute()
            val received = testCatalog(receiver, common)
            InstallFromCatalog(received).execute()
            assertThat(keys(received)).containsExactlyInAnyOrder("address", "country")

            DeleteDataType(id(producer, "country"), catalogVersion = null).execute()
            publish(dir, release(producer))
            val result = UpgradeCatalog(received).execute()

            assertThat(result.removedResources).containsExactly(RemovedResource("dataType", "country"))
            assertThat(keys(received)).containsExactly("address")
        }
    }

    @Test
    fun `an upgrade is refused when a data type the publisher dropped is used by another catalog`(@TempDir dir: Path) {
        val producer = testCatalog(createTenant("datatype-conflict-producer").id, common)
        val receiver = createTenant("datatype-conflict-receiver").id
        withMediator {
            CreateCatalog(producer.tenantKey, common, "Common").execute()
            create(producer, "address")
            create(producer, "country")
            RegisterCatalog(tenantKey = receiver, sourceUrl = publish(dir, release(producer)), authType = AuthType.NONE).execute()
            val received = testCatalog(receiver, common)
            InstallFromCatalog(received).execute()
            val people = testCatalog(receiver, CatalogKey.of("people"))
            CreateCatalog(receiver, people.key, "People").execute()
            DeclareCatalogDependency(people, received, catalogVersion = null).execute()
            create(people, "person", mapOf("type" to "object", "properties" to mapOf("country" to mapOf("\$ref" to "epistola:dataType/common/country"))))

            DeleteDataType(id(producer, "country"), catalogVersion = null).execute()
            publish(dir, release(producer))

            assertThatThrownBy { UpgradeCatalog(received).execute() }
                .isInstanceOf(CatalogUpgradeConflictException::class.java)
                .hasMessageContaining("Data type 'country' is used by dataType 'person'")
        }
    }

    @Test
    fun `a release that drops a data type along with the catalog it included from is received`() {
        val source = createTenant("datatype-dependency-producer").id
        val receiver = createTenant("datatype-dependency-receiver").id
        val producer = testCatalog(source, common)
        withMediator {
            listOf(base, common).forEach { CreateCatalog(source, it, it.value).execute() }
            create(testCatalog(source, base), "address")
            ImportCatalogZip(receiver, release(testCatalog(source, base)), provenance = upload).execute()

            DeclareCatalogDependency(producer, testCatalog(source, base), catalogVersion = null).execute()
            create(producer, "person", mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/base/address"))))
            create(producer, "country")
            ImportCatalogZip(receiver, release(producer), provenance = upload).execute()

            DeleteDataType(id(producer, "person"), catalogVersion = null).execute()
            UpdateCatalogDependencies(producer, emptyList(), catalogVersion = null).execute()
            // Refused while `person` stayed behind, including a data type of a catalog no longer declared.
            ImportCatalogZip(receiver, release(producer), provenance = upload).execute()

            assertThat(keys(testCatalog(receiver, common))).containsExactly("country")
            assertThat(GetCatalog(testCatalog(receiver, common)).query()!!.latestReleaseVersion).isEqualTo("2.0.0")
        }
    }
}
