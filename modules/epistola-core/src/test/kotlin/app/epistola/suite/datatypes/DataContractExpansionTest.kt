// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.catalog.commands.CatalogImportValidationException
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeclareCatalogDependency
import app.epistola.suite.catalog.commands.ExportCatalogZip
import app.epistola.suite.catalog.commands.ImportCatalogZip
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.releases.ReleaseChannel
import app.epistola.suite.catalog.releases.ReleaseProvenance
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.ImportTemplateInput
import app.epistola.suite.templates.commands.ImportTemplates
import app.epistola.suite.templates.commands.ImportVariantInput
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.contracts.queries.GetDataContractFields
import app.epistola.suite.templates.contracts.queries.ResolveDataContract
import app.epistola.suite.templates.contracts.queries.ResolveDataExamples
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withReleaseFingerprint
import app.epistola.suite.testing.zipOf
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/**
 * A contract whose references, followed, grow out of proportion is refused where it is saved,
 * released or imported (#1645), and one already stored is still read. Every schema here expands to
 * a few hundred thousand values at most, so a suite without the limit accepts it rather than running
 * out of memory.
 */
class DataContractExpansionTest : IntegrationTestBase() {
    @Autowired private lateinit var mapper: ObjectMapper

    private val letters = CatalogKey.of("letters")

    private fun catalog(name: String): CatalogId {
        val tenant = createTenant(name).id
        withMediator { CreateCatalog(tenant, letters, "Letters").execute() }
        return testCatalog(tenant, letters)
    }

    private fun json(value: Any): ObjectNode = mapper.valueToTree(value)

    private fun letter(catalog: CatalogId) = TemplateId(TemplateKey.of("letter"), catalog)

    private fun template(catalog: CatalogId, contract: Map<String, Any?>, example: Map<String, Any?> = emptyMap()) = withMediator {
        CreateDocumentTemplate(
            letter(catalog),
            "Letter",
            catalogVersion = null,
            dataModel = json(contract),
            dataExamples = listOf(DataExample(id = "first", name = "First", data = json(example))),
        ).execute()
    }

    /** Puts a template with [contract] in place as an install does, without the checks of a save: content from an earlier version. */
    private fun stored(catalog: CatalogId, contract: Map<String, Any?>) = withMediator {
        ImportTemplates(
            catalog = catalog,
            templates = listOf(
                ImportTemplateInput(
                    slug = "letter",
                    name = "Letter",
                    version = "1.0.0",
                    dataModel = json(contract),
                    dataExamples = listOf(DataExample(id = "first", name = "First", data = json(emptyMap<String, Any>()))),
                    templateModel = TestTemplateBuilder.buildMinimal(),
                    variants = listOf(ImportVariantInput(id = "initial", title = "Default", attributes = emptyMap(), templateModel = null, isDefault = true)),
                ),
            ),
            catalogVersion = null,
        ).execute()
    }

    /** An object of [levels] definitions, each with two properties of the next: twice as large at every level. */
    private fun doubling(levels: Int): Map<String, Any?> = mapOf(
        "type" to "object",
        "properties" to mapOf("root" to mapOf("\$ref" to "#/\$defs/level0")),
        "\$defs" to (0 until levels).associate { "level$it" to twice("#/\$defs/level${it + 1}") } + ("level$levels" to mapOf("type" to "string")),
    )

    private fun twice(ref: String) = mapOf("type" to "object", "properties" to mapOf("left" to mapOf("\$ref" to ref), "right" to mapOf("\$ref" to ref)))

    private fun dataType(catalog: CatalogId, key: String, schema: Map<String, Any?>, examples: List<DataTypeExampleEntry> = emptyList()) = withMediator {
        CreateDataType(DataTypeId(DataTypeKey.of(key), catalog), key, schema = schema, dataExamples = examples, catalogVersion = null).execute()
    }

    @Test
    fun `a contract that grows out of proportion is not saved, one of ordinary size is`() {
        val catalog = catalog("expansion-save")

        val created = assertThrows<ValidationException> { template(catalog, doubling(16)) }
        assertThat(created.code).isEqualTo(ValidationCode.DATA_CONTRACT_SCHEMA_INVALID)
        assertThat(created.message).contains("when its references are followed")

        template(catalog, doubling(6))
        val changed = assertThrows<ValidationException> { withMediator { UpdateDataContract(letter(catalog), dataModel = json(doubling(16)), catalogVersion = null).execute() } }
        assertThat(changed.field).isEqualTo("dataModel")
    }

    @Test
    fun `a data type that grows out of proportion through the ones it includes is not saved`() {
        val catalog = catalog("expansion-data-type")
        dataType(catalog, "level-0", mapOf("type" to "string"))

        val refused = assertThrows<ValidationException> {
            (1..16).forEach { dataType(catalog, "level-$it", twice("epistola:dataType/level-${it - 1}")) }
        }

        assertThat(refused.code).isEqualTo(ValidationCode.DATA_TYPE_SCHEMA_INVALID)
        assertThat(refused.field).isEqualTo("schema")
    }

    @Test
    fun `an example that grows out of proportion through the ones it takes is not saved`() {
        val catalog = catalog("expansion-example")
        fun taking(key: String) = mapOf("\$epistolaExample" to "epistola:dataType/$key#full")
        dataType(catalog, "level-0", mapOf("type" to "object"), listOf(DataTypeExampleEntry("full", "Full", mapOf("name" to "x"))))

        val refused = assertThrows<ValidationException> {
            (1..16).forEach { level ->
                val below = taking("level-${level - 1}")
                dataType(catalog, "level-$level", mapOf("type" to "object"), listOf(DataTypeExampleEntry("full", "Full", mapOf("left" to below, "right" to below))))
            }
        }

        assertThat(refused.code).isEqualTo(ValidationCode.DATA_TYPE_EXAMPLE_INVALID)
        assertThat(refused.field).isEqualTo("dataExamples")
    }

    @Test
    fun `a contract an earlier version stored is still read, and is refused when it is released`() {
        val catalog = catalog("expansion-stored")
        stored(catalog, doubling(16))

        // What rendering a release reads too: a contract without a data type is used as it is stored.
        val contract = withMediator { ResolveDataContract(letter(catalog), catalogVersion = null).query()!!.contract!! }
        assertThat(contract.fields.node).isEqualTo(json(doubling(16)))

        val refused = assertThrows<IllegalArgumentException> {
            withMediator {
                MarkCatalogReady(catalog, catalogVersion = null).execute()
                ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()
            }
        }
        assertThat(refused.message).contains("resources/template/letter.json").contains("when its references are followed")
    }

    @Test
    fun `a data type that grew under a contract leaves the contract readable, and is refused when it is released`() {
        val catalog = catalog("expansion-grown")
        dataType(catalog, "level-0", mapOf("type" to "object"), listOf(DataTypeExampleEntry("full", "Full", mapOf("name" to "x"))))
        (1..10).forEach {
            val below = mapOf("\$epistolaExample" to "epistola:dataType/level-${it - 1}#full")
            dataType(catalog, "level-$it", twice("epistola:dataType/level-${it - 1}"), listOf(DataTypeExampleEntry("full", "Full", mapOf("left" to below, "right" to below))))
        }
        template(
            catalog,
            mapOf("type" to "object", "properties" to mapOf("root" to mapOf("\$ref" to "epistola:dataType/level-10"))),
            mapOf("root" to mapOf("\$epistolaExample" to "epistola:dataType/level-10#full")),
        )
        // 100 fields, taken in 1024 times.
        val fields = (1..100).associate { "field$it" to mapOf("type" to "string") }
        val values = (1..100).associate { "field$it" to "x" }
        withMediator {
            UpdateDataType(DataTypeId(DataTypeKey.of("level-0"), catalog), "level-0", schema = mapOf("type" to "object", "properties" to fields), dataExamples = listOf(DataTypeExampleEntry("full", "Full", values)), catalogVersion = null).execute()
        }

        withMediator {
            val listed = GetDataContractFields(letter(catalog), catalogVersion = null).query()!!.fields!!
            assertThat(listed.node.at("/properties/root").propertyNames()).`as`("a reference not followed names no field").containsExactly("\$ref")
            val examples = ResolveDataExamples(letter(catalog), catalogVersion = null).query()!!
            assertThat(examples.examples.single().data.at("/root").propertyNames()).containsExactly("\$epistolaExample")
        }
        assertThrows<ValidationException>("data cannot be judged by it") { withMediator { ResolveDataContract(letter(catalog), catalogVersion = null).query() } }
        val refused = assertThrows<IllegalArgumentException> {
            withMediator {
                MarkCatalogReady(catalog, catalogVersion = null).execute()
                ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()
            }
        }
        assertThat(refused.message).contains("resources/template/letter.json").contains("when its references are followed")
    }

    @Test
    fun `a catalog holding a contract that grows out of proportion is not imported`() {
        val source = catalog("expansion-export")
        val receiver = createTenant("expansion-import").id
        template(source, mapOf("type" to "object"))
        val zip = withMediator {
            MarkCatalogReady(source, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = source, version = "1.0.0", catalogVersion = null).execute()
            ExportCatalogZip(source, "1.0.0").execute().zipBytes
        }

        val refused = assertThrows<CatalogImportValidationException> {
            withMediator { ImportCatalogZip(tenantKey = receiver, zipBytes = withContract(zip, doubling(16)), provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute() }
        }

        assertThat(refused.findings.single().path).isEqualTo("resources/template/letter.json.resource.dataModel")
        assertThat(refused.findings.single().message).contains("when its references are followed")
    }

    @Test
    fun `a contract that grows out of proportion through another catalog's data types is not imported`() {
        val source = catalog("expansion-shared-export")
        val common = CatalogKey.of("common")
        val shared = testCatalog(source.tenantKey, common)
        // Every data type on its own fits, and so does a contract with one of the last; one with ten does not.
        val fields = (1..100).associate { "field$it" to mapOf("type" to "string") }
        withMediator { CreateCatalog(source.tenantKey, common, "Common").execute() }
        dataType(shared, "level-0", mapOf("type" to "object", "properties" to fields))
        (1..5).forEach { dataType(shared, "level-$it", twice("epistola:dataType/level-${it - 1}")) }
        fun contract(uses: Int) = mapOf("type" to "object", "properties" to (1..uses).associate { "use$it" to mapOf("\$ref" to "epistola:dataType/common/level-5") })
        val (commonZip, lettersZip) = withMediator {
            MarkCatalogReady(shared, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = shared, version = "1.0.0", catalogVersion = null).execute()
            DeclareCatalogDependency(source, shared, catalogVersion = null).execute()
            template(source, contract(uses = 1))
            MarkCatalogReady(source, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = source, version = "1.0.0", catalogVersion = null).execute()
            ExportCatalogZip(shared, "1.0.0").execute().zipBytes to ExportCatalogZip(source, "1.0.0").execute().zipBytes
        }
        fun import(receiver: TenantKey, zip: ByteArray) = withMediator { ImportCatalogZip(tenantKey = receiver, zipBytes = zip, provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute() }

        val fitting = createTenant("expansion-shared-fits").id
        import(fitting, commonZip)
        import(fitting, lettersZip)

        val receiver = createTenant("expansion-shared-import").id
        import(receiver, commonZip)
        val refused = assertThrows<ValidationException> { import(receiver, withContract(lettersZip, contract(uses = 10))) }
        // One below the release a tenant has is recorded beside it, by another way.
        val older = assertThrows<ValidationException> { import(fitting, withContract(lettersZip, contract(uses = 10), version = "0.9.0")) }

        listOf(refused, older).forEach { assertThat(it.message).contains("template/letter").contains("when its references are followed") }
        assertThat(withMediator { GetCatalog(testCatalog(receiver, letters)).query() }).`as`("nothing of it is left").isNull()
    }

    /** [zip] with [contract] as the letter's data contract, as release [version] when given, under its own fingerprint. */
    private fun withContract(zip: ByteArray, contract: Map<String, Any?>, version: String? = null): ByteArray {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { source -> generateSequence { source.nextEntry }.forEach { entries[it.name] = source.readAllBytes() } }
        val path = entries.keys.single { it.endsWith("template/letter.json") }
        val detail = mapper.readTree(entries.getValue(path)) as ObjectNode
        (detail.get("resource") as ObjectNode).set("dataModel", json(contract))
        entries[path] = mapper.writeValueAsBytes(detail)
        if (version != null) {
            val manifest = mapper.readTree(entries.getValue("catalog.json")) as ObjectNode
            (manifest.get("release") as ObjectNode).put("version", version).remove("releaseId")
            entries["catalog.json"] = mapper.writeValueAsBytes(manifest)
        }
        return withReleaseFingerprint(zipOf(entries))
    }
}
