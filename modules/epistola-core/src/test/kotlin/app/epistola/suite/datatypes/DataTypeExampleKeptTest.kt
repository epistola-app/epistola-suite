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
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.ContentVersions
import app.epistola.suite.catalog.releases.CreateCatalogDraft
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.catalog.revisions.DraftResources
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
import app.epistola.suite.templates.commands.UpdateDataExample
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.validation.DataModelValidationException
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * An example of a data type that something takes its value from is not lost, by whichever way the data
 * type changes: a save at the same moment, a merge, or a dependency's newer release.
 */
class DataTypeExampleKeptTest : IntegrationTestBase() {
    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var jdbi: Jdbi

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
    private fun createParty(catalog: CatalogId, catalogVersion: CatalogReleaseRef? = null) = CreateDataType(
        catalog.dataType("party"),
        "Party",
        schema = mapOf("\$ref" to "epistola:dataType/address"),
        dataExamples = listOf(takes("first", "address#utrecht")),
        catalogVersion = catalogVersion,
    ).execute()

    private fun takes(key: String, example: String) = DataTypeExampleEntry(key, key, mapOf("\$epistolaExample" to "epistola:dataType/$example"))

    private fun updateAddress(catalog: CatalogId, examples: List<DataTypeExampleEntry>, catalogVersion: CatalogReleaseRef? = null) = UpdateDataType(catalog.dataType("address"), "Address", schema = schema, dataExamples = examples, catalogVersion = catalogVersion).execute()

    private fun CatalogId.letter() = TemplateId(TemplateKey.of("letter"), this)

    private val contract: ObjectNode by lazy { mapper.valueToTree(mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address")))) }

    private fun example(data: Map<String, Any?>) = DataExample(id = "first", name = "First", data = mapper.valueToTree(data))

    private fun taking(example: String) = mapOf("to" to mapOf("\$epistolaExample" to "epistola:dataType/$example"))

    /** A template whose example takes `address#utrecht`, with a data contract or without. */
    private fun createLetter(catalog: CatalogId, dataModel: ObjectNode? = contract, data: Map<String, Any?> = taking("address#utrecht")) = CreateDocumentTemplate(catalog.letter(), "Letter", catalogVersion = null, dataModel = dataModel, dataExamples = listOf(example(data))).execute()

    private fun removeExample(catalog: CatalogId, catalogVersion: CatalogReleaseRef? = null) = UpdateDataType(catalog.dataType("address"), "Address", schema = schema, dataExamples = emptyList(), catalogVersion = catalogVersion).execute()

    /** What becomes of removing the example while [use] of it is saved but not committed. */
    private fun removingWhile(catalog: CatalogId, use: () -> Unit): Throwable? = whileHeldOpen(
        hold = { withMediator { use() } },
        contend = { runCatching { withMediator { removeExample(catalog) } }.exceptionOrNull() },
    )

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
    fun `an example is not removed while a template without a data contract takes it`() {
        val created = catalog("example-race-create")
        assertThat(removingWhile(created) { createLetter(created, dataModel = null) }).hasMessageContaining("template 'letter' takes its value from it")

        val saved = catalog("example-race-contract")
        withMediator { createLetter(saved, dataModel = null, data = emptyMap()) }
        assertThat(removingWhile(saved) { UpdateDataContract(saved.letter(), dataExamples = listOf(example(taking("address#utrecht"))), catalogVersion = null).execute() })
            .hasMessageContaining("template 'letter' takes its value from it")

        val edited = catalog("example-race-example")
        withMediator { createLetter(edited, dataModel = null, data = emptyMap()) }
        assertThat(removingWhile(edited) { UpdateDataExample(edited.letter(), "first", data = mapper.valueToTree(taking("address#utrecht")), catalogVersion = null).execute() })
            .hasMessageContaining("template 'letter' takes its value from it")
    }

    @Test
    fun `a template without a data contract does not take an example that is not there`() {
        val catalog = catalog("example-none")
        withMediator {
            assertThatThrownBy { createLetter(catalog, dataModel = null, data = taking("address#gone")) }.isInstanceOf(DataModelValidationException::class.java)
            createLetter(catalog, dataModel = null, data = emptyMap())
            assertThatThrownBy { UpdateDataContract(catalog.letter(), dataExamples = listOf(example(taking("address#gone"))), catalogVersion = null).execute() }.isInstanceOf(DataModelValidationException::class.java)
            assertThatThrownBy { UpdateDataExample(catalog.letter(), "first", data = mapper.valueToTree(taking("address#gone")), catalogVersion = null).execute() }.isInstanceOf(DataModelValidationException::class.java)
        }
    }

    /** Saves the data type `party` by [change], while `address` is being saved: each takes an example of the other. */
    private fun savingEachOther(key: String, change: (CatalogId) -> UpdateDataType): DataType? {
        val catalog = catalog(key)
        withMediator {
            createParty(catalog)
            updateAddress(catalog, listOf(utrecht, takes("home", "party#first")))
        }
        return whileHeldOpen(
            hold = { jdbi.useHandle<Exception> { DraftResources.lockRevision(it, ContentVersion(catalog, ContentVersions.next(it, catalog)), "dataType", "address") } },
            contend = { withMediator { change(catalog).execute() } },
            // Saving the address needs the party, which the other must not hold while it waits for the address.
            then = { withMediator { updateAddress(catalog, listOf(utrecht, takes("home", "party#first"))) } },
        )
    }

    @Test
    fun `two data types that take examples of each other are saved at the same moment`() {
        val saved = savingEachOther("example-lock-order") { catalog ->
            UpdateDataType(catalog.dataType("party"), "Party renamed", schema = mapOf("\$ref" to "epistola:dataType/address"), dataExamples = listOf(takes("first", "address#utrecht")), catalogVersion = null)
        }

        assertThat(saved?.name).isEqualTo("Party renamed")
    }

    @Test
    fun `they are also saved at the same moment when one change leaves its examples as they are`() {
        val saved = savingEachOther("example-lock-order-kept") { catalog -> UpdateDataType(catalog.dataType("party"), name = "Party renamed", catalogVersion = null) }

        assertThat(saved?.name).isEqualTo("Party renamed")
        assertThat(saved?.dataExamples?.map { it.key }).containsExactly("first")
    }

    /** A release 2.0.0 of [catalog] that differs from 1.0.0 by [change], which its next version does not have. */
    private fun releasedBeside(catalog: CatalogId, change: (CatalogReleaseRef) -> Unit) {
        mediator.releaseNext(catalog)
        val beside = CatalogReleaseRef(catalog, DraftRef.Id(requireNotNull(CreateCatalogDraft(catalog, "Beside").execute().versionId)))
        change(beside)
        MarkCatalogReady(catalog, catalogVersion = beside).execute()
        ReleaseCatalogDraft(catalog = catalog, version = "2.0.0", catalogVersion = beside).execute()
    }

    @Test
    fun `an example a merge brings a use of is not removed at the same moment`() {
        val catalog = catalog("example-merge-race")
        withMediator { releasedBeside(catalog) { createParty(catalog, it) } }

        assertThat(removingWhile(catalog) { MergeReleaseIntoDraft(catalog, "2.0.0", catalogVersion = null).execute() })
            .hasMessageContaining("data type 'party' takes its value from it")
    }

    @Test
    fun `a merge does not make examples take values from each other in a circle`() {
        val catalog = catalog("example-merge-circle")
        withMediator {
            CreateDataType(catalog.dataType("party"), "Party", schema = schema, dataExamples = listOf(utrecht), catalogVersion = null).execute()
            releasedBeside(catalog) { beside -> updateAddress(catalog, listOf(takes("utrecht", "party#utrecht")), beside) }
            UpdateDataType(catalog.dataType("party"), "Party", schema = schema, dataExamples = listOf(takes("utrecht", "address#utrecht")), catalogVersion = null).execute()

            assertThatThrownBy { MergeReleaseIntoDraft(catalog, "2.0.0", catalogVersion = null).execute() }.isInstanceOf(MergeRefusedException::class.java).hasMessageContaining("party")
        }
    }

    @Test
    fun `a merge does not move a dependency to a release without an example the draft takes`() {
        val tenant = createTenant("example-merge-dependency").id
        val catalog = testCatalog(tenant, letters)
        val source = testCatalog(tenant, common)
        withMediator {
            listOf(common, letters).forEach { CreateCatalog(tenant, it, it.value).execute() }
            CreateDataType(source.dataType("address"), "Address", schema = schema, dataExamples = listOf(utrecht), catalogVersion = null).execute()
            mediator.releaseNext(source)
            DeclareCatalogDependency(catalog, source, catalogVersion = null).execute()
            CreateDataType(catalog.dataType("other"), "Other", schema = schema, catalogVersion = null).execute()
            releasedBeside(catalog) { beside ->
                removeExample(source)
                mediator.releaseNext(source)
                UpgradeCatalogDependencies(catalog, catalogVersion = beside).execute()
            }
            createLetter(catalog, dataModel = null, data = taking("common/address#utrecht"))

            assertThatThrownBy { MergeReleaseIntoDraft(catalog, "2.0.0", catalogVersion = null).execute() }
                .isInstanceOf(MergeRefusedException::class.java).hasMessageContaining("template 'letter'").hasMessageContaining("utrecht")
        }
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
