// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts

import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.ImportCatalogZip
import app.epistola.suite.catalog.commands.InstallStatus
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.releases.ReleaseChannel
import app.epistola.suite.catalog.releases.ReleaseProvenance
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.generation.GenerationService
import app.epistola.suite.generation.release.ReleaseRef
import app.epistola.suite.generation.release.ReleaseRenderSource
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.UpdateDataExample
import app.epistola.suite.templates.commands.variants.MarkVariantReady
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.contracts.queries.CheckDataContractChange
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.model.Node
import app.epistola.suite.templates.model.Slot
import app.epistola.suite.templates.model.TemplateDocument
import app.epistola.suite.templates.model.ThemeRef
import app.epistola.suite.templates.validation.DataModelValidationException
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.exportReleased
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/** A template's `checkFormats` (contract ADR 0009 part 2): whether its contract's formats are checked. */
class DataContractFormatChecksTest : IntegrationTestBase() {
    @Autowired private lateinit var generation: GenerationService

    @Autowired private lateinit var validator: JsonSchemaValidator

    @Autowired private lateinit var renderSource: ReleaseRenderSource

    @Autowired private lateinit var mapper: ObjectMapper

    private val draft7 = "http://json-schema.org/draft-07/schema#"
    private val draft2020 = "https://json-schema.org/draft/2020-12/schema"
    private val good = mapOf("email" to "info@epistola.app")
    private val bad = mapOf("email" to "hello")

    private fun contract(dialect: String) = mapOf("\$schema" to dialect, "type" to "object", "properties" to mapOf("email" to mapOf("type" to "string", "format" to "email")))

    private fun catalog(name: String): CatalogId {
        val tenant = createTenant(name).id
        withMediator { CreateCatalog(tenant, CatalogKey.of("letters"), "Letters").execute() }
        return testCatalog(tenant, CatalogKey.of("letters"))
    }

    private fun json(value: Any): ObjectNode = mapper.valueToTree(value)

    private fun template(catalog: CatalogId) = TemplateId(TemplateKey.of("letter"), catalog)

    private fun create(catalog: CatalogId, dialect: String, example: Map<String, Any?>, checkFormats: Boolean? = null) = withMediator {
        CreateDocumentTemplate(
            template(catalog),
            "Letter",
            catalogVersion = null,
            dataModel = json(contract(dialect)),
            dataExamples = listOf(DataExample(id = "first", name = "First", data = json(example))),
            checkFormats = checkFormats,
        ).execute()
    }

    private fun accepts(catalog: CatalogId, data: Map<String, Any?>) = withMediator { generation.validatePreviewData(catalog, TemplateKey.of("letter"), data).valid }

    private fun stored(catalog: CatalogId) = withMediator { GetDataContract(template(catalog), catalogVersion = null).query()!! }

    @Test
    fun `without checkFormats a contract's formats are checked as its dialect has them, as before`() {
        val draft7Catalog = catalog("formats-missing-draft7")
        assertThrows<DataModelValidationException> { create(draft7Catalog, draft7, bad) }
        create(draft7Catalog, draft7, good)
        assertThat(stored(draft7Catalog).checkFormats).isNull()
        assertThat(accepts(draft7Catalog, bad)).isFalse()

        val draft2020Catalog = catalog("formats-missing-2020")
        create(draft2020Catalog, draft2020, bad)
        assertThat(accepts(draft2020Catalog, bad)).isTrue()
    }

    @Test
    fun `checkFormats off leaves even a draft 7 contract's formats notes, and an edit that does not name it keeps it`() {
        val catalog = catalog("formats-off-draft7")
        create(catalog, draft7, good)
        withMediator { UpdateDataContract(template(catalog), checkFormats = false, catalogVersion = null).execute() }
        assertThat(stored(catalog).checkFormats).isFalse()
        assertThat(accepts(catalog, bad)).isTrue()

        // An example saved with a value the format would refuse, without naming checkFormats.
        withMediator { UpdateDataExample(template(catalog), "first", data = json(bad), catalogVersion = null).execute() }
        withMediator { UpdateDataContract(template(catalog), dataModel = json(contract(draft7)), catalogVersion = null).execute() }
        assertThat(stored(catalog).checkFormats).`as`("kept by edits that do not name it").isFalse()
        assertThat(accepts(catalog, bad)).isTrue()
    }

    @Test
    fun `checkFormats on checks a 2020-12 contract's formats, from creating the template on`() {
        val catalog = catalog("formats-on-2020")
        assertThrows<DataModelValidationException> { create(catalog, draft2020, bad, checkFormats = true) }
        create(catalog, draft2020, good, checkFormats = true)
        assertThat(stored(catalog).checkFormats).isTrue()
        assertThat(accepts(catalog, bad)).isFalse()

        val turnedOn = catalog("formats-turned-on-2020")
        create(turnedOn, draft2020, bad)
        val refused = assertThrows<DataModelValidationException> {
            withMediator { UpdateDataContract(template(turnedOn), checkFormats = true, catalogVersion = null).execute() }
        }
        assertThat(refused.validationErrors.values.flatten().map { it.path }).containsExactly("/email")
    }

    @Test
    fun `a default is judged as data is, by checkFormats and not by the dialect`() {
        fun withDefault(dialect: String) = json(contract(dialect) + ("properties" to mapOf("email" to mapOf("type" to "string", "format" to "email", "default" to "hello"))))
        fun save(catalog: CatalogId, dialect: String, checkFormats: Boolean) = withMediator {
            UpdateDataContract(template(catalog), dataModel = withDefault(dialect), checkFormats = checkFormats, catalogVersion = null).execute()
        }

        val on = catalog("formats-default-on")
        create(on, draft2020, good)
        val refused = assertThrows<ValidationException>("generation would fill in a value it then refuses") { save(on, draft2020, checkFormats = true) }
        assertThat(refused.message).startsWith("Property \"$.email\" has an invalid \"default\" value:")

        // Saved while formats are notes, it is refused once they are to be checked.
        save(on, draft2020, checkFormats = false)
        assertThrows<ValidationException> { withMediator { UpdateDataContract(template(on), checkFormats = true, catalogVersion = null).execute() } }

        val off = catalog("formats-default-off")
        create(off, draft7, good)
        save(off, draft7, checkFormats = false)
        assertThat(accepts(off, emptyMap())).isTrue()
    }

    @Test
    fun `a release judges data with the checkFormats it released, while the draft moves on`() {
        val catalog = catalog("formats-release")
        create(catalog, draft2020, good, checkFormats = true)
        val variant = VariantId(VariantKey.INITIAL, template(catalog))
        withMediator {
            UpdateVariantContent(variant, model(), catalogVersion = null).execute()
            MarkVariantReady(variant, catalogVersion = null).execute()
            MarkCatalogReady(catalog, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()
            UpdateDataContract(template(catalog), checkFormats = false, catalogVersion = null).execute()
        }

        val tenant = withMediator { GetTenant(catalog.tenantKey).query()!! }
        val released = renderSource.resolve(tenant, ReleaseRef(catalog, "1.0.0"), "letter", VariantKey.INITIAL.value).dataModel!!
        assertThat(validator.validate(released.schema, json(bad))).`as`("the release checks formats").isNotEmpty()
        assertThat(accepts(catalog, bad)).`as`("the draft no longer does").isTrue()
    }

    @Test
    fun `the contract editor warns that checking formats breaks what the base release accepted`() {
        val catalog = catalog("formats-change-check")
        create(catalog, draft2020, good)
        val variant = VariantId(VariantKey.INITIAL, template(catalog))
        withMediator {
            UpdateVariantContent(variant, model(), catalogVersion = null).execute()
            MarkVariantReady(variant, catalogVersion = null).execute()
            MarkCatalogReady(catalog, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()
        }
        val schema = json(contract(draft2020))
        val turnedOn = withMediator { CheckDataContractChange(template(catalog), schema, checkFormats = true).query() }
        assertThat(turnedOn.breakingChanges.map { it.description }).containsExactly("its data contract's formats are checked now, which rejects values that do not match them")
        assertThat(turnedOn.added).hasSize(1)
        assertThat(withMediator { CheckDataContractChange(template(catalog), schema, checkFormats = false).query() }.breakingChanges).isEmpty()

        // Saved, the warning stays, but it is no longer new.
        withMediator { UpdateDataContract(template(catalog), checkFormats = true, catalogVersion = null).execute() }
        val saved = withMediator { CheckDataContractChange(template(catalog), schema, checkFormats = true).query() }
        assertThat(saved.breakingChanges).hasSize(1)
        assertThat(saved.added).isEmpty()
    }

    @Test
    fun `checkFormats travels with a release into another tenant`() {
        val catalog = catalog("formats-export")
        create(catalog, draft7, good, checkFormats = false)
        val variant = VariantId(VariantKey.INITIAL, template(catalog))
        val zip = withMediator {
            UpdateVariantContent(variant, model(), catalogVersion = null).execute()
            MarkVariantReady(variant, catalogVersion = null).execute()
            mediator.exportReleased(catalog).zipBytes
        }

        val target = createTenant("formats-import").id
        val imported = withMediator {
            val result = ImportCatalogZip(tenantKey = target, zipBytes = zip, provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute()
            assertThat(result.results).allSatisfy { assertThat(it.status).isNotEqualTo(InstallStatus.FAILED) }
            result.catalog!!
        }
        assertThat(stored(imported).checkFormats).isFalse()
        assertThat(accepts(imported, bad)).isTrue()
    }

    private fun model(): TemplateDocument = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf("root" to Node(id = "root", type = "root", slots = listOf("children")), "text" to Node(id = "text", type = "text")),
        slots = mapOf("children" to Slot(id = "children", nodeId = "root", name = "children", children = listOf("text"))),
        themeRef = ThemeRef.Inherit,
    )

    @Test
    fun `checking formats breaks nothing for a contract with only date-times, which are always checked`() {
        val catalog = catalog("formats-date-time")
        val dates = json(mapOf("\$schema" to draft2020, "type" to "object", "properties" to mapOf("at" to mapOf("type" to "string", "format" to "date-time"))))
        val variant = VariantId(VariantKey.INITIAL, template(catalog))
        withMediator {
            CreateDocumentTemplate(
                template(catalog),
                "Letter",
                catalogVersion = null,
                dataModel = dates,
                dataExamples = listOf(DataExample(id = "first", name = "First", data = json(mapOf("at" to "2026-12-30T12:00:00Z")))),
                checkFormats = false,
            ).execute()
            UpdateVariantContent(variant, model(), catalogVersion = null).execute()
            MarkVariantReady(variant, catalogVersion = null).execute()
            MarkCatalogReady(catalog, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()
        }
        assertThat(accepts(catalog, mapOf("at" to "tomorrow"))).`as`("refused though formats are not checked").isFalse()

        assertThat(withMediator { CheckDataContractChange(template(catalog), dates, checkFormats = true).query() }.breakingChanges).isEmpty()
    }
}
