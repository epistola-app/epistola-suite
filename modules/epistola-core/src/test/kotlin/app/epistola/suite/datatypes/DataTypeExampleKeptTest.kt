// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeclareCatalogDependency
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.commands.UpgradeCatalogDependencies
import app.epistola.suite.catalog.merge.MergeRefusedException
import app.epistola.suite.catalog.merge.MergeReleaseIntoDraft
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CreateCatalogDraft
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * An example of a data type that something takes its value from is not lost, by whichever way the data
 * type changes: a save at the same moment, a merge, or a dependency's newer release.
 */
class DataTypeExampleKeptTest : IntegrationTestBase() {
    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var transactions: PlatformTransactionManager

    private val letters = CatalogKey.of("letters")
    private val common = CatalogKey.of("common")

    private val schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string")))
    private val utrecht = DataTypeExampleEntry("utrecht", "Utrecht", mapOf("city" to "Utrecht"))

    private fun CatalogId.dataType(key: String) = DataTypeId(DataTypeKey.of(key), this)

    private fun catalog(name: String): CatalogId {
        val tenant = createTenant(name).id
        val catalog = testCatalog(tenant, letters)
        withMediator {
            CreateCatalog(tenant, letters, "Letters").execute()
            CreateDataType(catalog.dataType("address"), "Address", schema = schema, dataExamples = listOf(utrecht), catalogVersion = null).execute()
        }
        return catalog
    }

    /** A data type whose example is `address#utrecht`. */
    private fun createParty(catalog: CatalogId) = CreateDataType(
        catalog.dataType("party"),
        "Party",
        schema = mapOf("\$ref" to "epistola:dataType/address"),
        dataExamples = listOf(DataTypeExampleEntry("first", "First", mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht"))),
        catalogVersion = null,
    ).execute()

    /** A template whose example takes `address#utrecht`. */
    private fun createLetter(catalog: CatalogId) = CreateDocumentTemplate(
        TemplateId(TemplateKey.of("letter"), catalog),
        "Letter",
        catalogVersion = null,
        dataModel = mapper.valueToTree(mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address")))),
        dataExamples = listOf(DataExample(id = "first", name = "First", data = mapper.valueToTree(mapOf("to" to mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht"))))),
    ).execute()

    private fun removeExample(catalog: CatalogId, catalogVersion: CatalogReleaseRef? = null) = UpdateDataType(catalog.dataType("address"), "Address", schema = schema, dataExamples = emptyList(), catalogVersion = catalogVersion).execute()

    /** What becomes of removing the example while [use] of it is saved but not committed. */
    private fun removingWhile(catalog: CatalogId, use: () -> Unit): Throwable? {
        lateinit var removal: CompletableFuture<Unit>
        withMediator {
            TransactionTemplate(transactions).executeWithoutResult {
                use()
                removal = CompletableFuture.runAsync { withMediator { removeExample(catalog) } }.thenApply { }
                // Either done, or waiting for this transaction.
                try {
                    removal.get(2, TimeUnit.SECONDS)
                } catch (_: TimeoutException) {
                } catch (_: ExecutionException) {
                }
            }
        }
        return runCatching { removal.get(20, TimeUnit.SECONDS) }.exceptionOrNull()?.cause
    }

    @Test
    fun `an example is not removed while a data type taking it is being saved`() {
        val catalog = catalog("example-race-data-type")

        assertThat(removingWhile(catalog) { createParty(catalog) }).isInstanceOf(ValidationException::class.java).hasMessageContaining("data type 'party' takes its value from it")
    }

    @Test
    fun `an example is not removed while a template taking it is being saved`() {
        val catalog = catalog("example-race-template")

        assertThat(removingWhile(catalog) { createLetter(catalog) }).isInstanceOf(ValidationException::class.java).hasMessageContaining("template 'letter' takes its value from it")
    }

    @Test
    fun `a merge does not remove an example the draft takes a value from`() {
        val catalog = catalog("example-merge")
        withMediator {
            mediator.releaseNext(catalog)
            val fewer = CatalogReleaseRef(catalog, DraftRef.Id(requireNotNull(CreateCatalogDraft(catalog, "Fewer").execute().versionId)))
            removeExample(catalog, fewer)
            MarkCatalogReady(catalog, catalogVersion = fewer).execute()
            ReleaseCatalogDraft(catalog = catalog, version = "2.0.0", catalogVersion = fewer).execute()
            createParty(catalog)

            assertThatThrownBy { MergeReleaseIntoDraft(catalog, "2.0.0", catalogVersion = null).execute() }
                .isInstanceOf(MergeRefusedException::class.java)
                .hasMessageContaining("data type 'party'").hasMessageContaining("utrecht")
        }
    }

    @Test
    fun `a template without a data contract is not released with an example that is gone`() {
        val tenant = createTenant("example-no-contract").id
        val catalog = testCatalog(tenant, letters)
        val source = testCatalog(tenant, common)
        withMediator {
            listOf(common, letters).forEach { CreateCatalog(tenant, it, it.value).execute() }
            CreateDataType(source.dataType("address"), "Address", schema = schema, dataExamples = listOf(utrecht), catalogVersion = null).execute()
            mediator.releaseNext(source)
            DeclareCatalogDependency(catalog, source, catalogVersion = null).execute()
            CreateDocumentTemplate(
                TemplateId(TemplateKey.of("letter"), catalog),
                "Letter",
                catalogVersion = null,
                dataExamples = listOf(DataExample(id = "first", name = "First", data = mapper.valueToTree(mapOf("to" to mapOf("\$epistolaExample" to "epistola:dataType/common/address#utrecht"))))),
            ).execute()
            mediator.releaseNext(catalog)
            removeExample(source)
            mediator.releaseNext(source)
            UpgradeCatalogDependencies(catalog, catalogVersion = null).execute()
            MarkCatalogReady(catalog, catalogVersion = null).execute()

            assertThatThrownBy { ReleaseCatalogDraft(catalog = catalog, version = "2.0.0", catalogVersion = null).execute() }
                .isInstanceOf(ValidationException::class.java)
                .hasMessageContaining("template 'letter'").hasMessageContaining("has no example 'utrecht'")
        }
    }
}
