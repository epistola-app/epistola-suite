// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog.merge

import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CreateCatalogDraft
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.DeleteDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper

/** A merge says which data type a resource it takes needs, as it does for a theme or a stencil (#1689). */
class MergeDataTypeReferencesTest : IntegrationTestBase() {
    @Autowired private lateinit var mapper: ObjectMapper

    @Test
    fun `a template and a data type taken from the release need the data type the draft removed`() {
        val catalog = testCatalog(createTenant("Merge Data Type").id, CatalogKey.of("letters"))
        val address = DataTypeId(DataTypeKey.of("address"), catalog)
        val including = mapOf("type" to "object", "properties" to mapOf("to" to mapOf("\$ref" to "epistola:dataType/address")))
        withMediator {
            CreateCatalog(catalog.tenantKey, catalog.key, "Letters").execute()
            CreateDataType(address, "Address", schema = mapOf("type" to "object"), catalogVersion = null).execute()
            MarkCatalogReady(catalog, catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = catalog, version = "1.0.0", catalogVersion = null).execute()

            val fix = CatalogReleaseRef(catalog, DraftRef.Id(CreateCatalogDraft(catalog, "Fix", "1.0.0").execute().versionId))
            CreateDataType(DataTypeId(DataTypeKey.of("person"), catalog), "Person", schema = including, catalogVersion = fix).execute()
            CreateDocumentTemplate(
                TemplateId(TemplateKey.of("letter"), catalog),
                "Letter",
                catalogVersion = fix,
                dataModel = mapper.valueToTree(including),
                dataExamples = listOf(DataExample(id = "first", name = "First", data = mapper.createObjectNode())),
            ).execute()
            MarkCatalogReady(catalog, catalogVersion = fix).execute()
            ReleaseCatalogDraft(catalog = catalog, version = "1.1.0", catalogVersion = fix).execute()
            DeleteDataType(address, catalogVersion = null).execute()

            val taken = PreviewDraftMerge(catalog, "1.1.0", catalogVersion = null).query().taken.associate { it.contentKey to it.needs }
            assertThat(taken).containsExactlyInAnyOrderEntriesOf(mapOf("template/letter" to listOf("dataType/address"), "dataType/person" to listOf("dataType/address")))

            assertThatThrownBy { MergeReleaseIntoDraft(catalog, "1.1.0", catalogVersion = null).execute() }
                .isInstanceOf(MergeRefusedException::class.java)
                .hasMessageContaining("template 'letter' uses data type 'address', which this catalog does not have")
        }
    }
}
