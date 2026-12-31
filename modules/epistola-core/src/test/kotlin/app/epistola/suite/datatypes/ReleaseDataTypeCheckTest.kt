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
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper

/**
 * A release is judged with the data types of the catalogs it uses, at the releases it is cut with
 * (ADR 0061 section 7, #1687): moving to a release of `common` in which `address` changed can make
 * examples of `letters` invalid that nobody edited.
 */
class ReleaseDataTypeCheckTest : IntegrationTestBase() {
    @Autowired private lateinit var mapper: ObjectMapper

    private val common = CatalogKey.of("common")
    private val letters = CatalogKey.of("letters")

    private val schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string"), "street" to mapOf("type" to "string")))
    private val utrecht = DataTypeExampleEntry("utrecht", "Utrecht", mapOf("city" to "Utrecht"))
    private val address = mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/common/address")))

    private fun CatalogId.dataType(key: String) = DataTypeId(DataTypeKey.of(key), this)

    /** `letters`, released with `common` 1.0.0; [content] fills it. */
    private fun released(name: String, content: (CatalogId) -> Unit): CatalogId {
        val tenant = createTenant(name).id
        val catalog = testCatalog(tenant, letters)
        withMediator {
            listOf(common, letters).forEach { CreateCatalog(tenant, it, it.value).execute() }
            CreateDataType(testCatalog(tenant, common).dataType("address"), "Address", schema = schema, dataExamples = listOf(utrecht), catalogVersion = null).execute()
            mediator.releaseNext(testCatalog(tenant, common))
            DeclareCatalogDependency(catalog, testCatalog(tenant, common), catalogVersion = null).execute()
            content(catalog)
            mediator.releaseNext(catalog)
        }
        return catalog
    }

    private fun letter(catalog: CatalogId, data: Map<String, Any?>) {
        CreateDocumentTemplate(
            TemplateId(TemplateKey.of("letter"), catalog),
            "Letter",
            catalogVersion = null,
            dataModel = mapper.valueToTree(address),
            dataExamples = listOf(DataExample(id = "first", name = "First", data = mapper.valueToTree(data))),
        ).execute()
    }

    /** `common` 2.0.0 with `address` as given, which `letters` moves to and is released with. */
    private fun releaseWith(catalog: CatalogId, changed: Map<String, Any?> = schema, examples: List<DataTypeExampleEntry> = listOf(utrecht)) = withMediator {
        val source = testCatalog(catalog.tenantKey, common)
        UpdateDataType(source.dataType("address"), "Address", schema = changed, dataExamples = examples, catalogVersion = null).execute()
        mediator.releaseNext(source)
        UpgradeCatalogDependencies(catalog, catalogVersion = null).execute()
        MarkCatalogReady(catalog, catalogVersion = null).execute()
        ReleaseCatalogDraft(catalog = catalog, version = "2.0.0", catalogVersion = null).execute()
    }

    @Test
    fun `a template example naming an example its data type no longer has refuses the release`() {
        val catalog = released("datatype-release-example") { letter(it, mapOf("to" to mapOf("\$epistolaExample" to "epistola:dataType/common/address#utrecht"))) }

        val refused = assertThrows<ValidationException> { releaseWith(catalog, examples = emptyList()) }

        assertThat(refused.message).contains("template 'letter'").contains("has no example 'utrecht'")
    }

    @Test
    fun `a template example a narrowed data type refuses refuses the release`() {
        val catalog = released("datatype-release-narrowed") { letter(it, mapOf("to" to mapOf("city" to "Utrecht"))) }

        val refused = assertThrows<ValidationException> { releaseWith(catalog, changed = schema + ("required" to listOf("street")), examples = emptyList()) }

        assertThat(refused.message).contains("template 'letter'").contains("street")
    }

    @Test
    fun `a data type's own example is judged through the data type it includes`() {
        val catalog = released("datatype-release-nested") {
            CreateDataType(it.dataType("person"), "Person", schema = address, dataExamples = listOf(DataTypeExampleEntry("someone", "Someone", mapOf("to" to mapOf("city" to "Utrecht")))), catalogVersion = null).execute()
        }

        val refused = assertThrows<ValidationException> { releaseWith(catalog, changed = schema + ("required" to listOf("street")), examples = emptyList()) }

        assertThat(refused.message).contains("data type 'person'").contains("street")
    }

    @Test
    fun `a change the examples still fit is released`() {
        val catalog = released("datatype-release-fits") { letter(it, mapOf("to" to mapOf("\$epistolaExample" to "epistola:dataType/common/address#utrecht"))) }

        val released = releaseWith(catalog, changed = schema + ("required" to listOf("city")))

        assertThat(released.version).isEqualTo("2.0.0")
    }
}
