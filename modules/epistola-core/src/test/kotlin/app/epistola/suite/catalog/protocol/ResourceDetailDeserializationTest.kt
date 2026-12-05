// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.catalog.protocol

import app.epistola.suite.catalog.CATALOG_SCHEMA_VERSION
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.templates.validation.validate
import app.epistola.suite.testing.IntegrationTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ResourceLoader
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

class ResourceDetailDeserializationTest : IntegrationTestBase() {

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    @Autowired
    private lateinit var resourceLoader: ResourceLoader

    @Autowired
    private lateinit var jsonSchemaValidator: JsonSchemaValidator

    @Test
    fun `deserialize template resource detail`() {
        val json = resourceLoader.getResource("classpath:epistola/catalogs/fixture/resources/templates/hello-world.json").contentAsByteArray
        val detail = objectMapper.readValue(json, ResourceDetail::class.java)

        assertThat(detail.schemaVersion).isEqualTo(CATALOG_SCHEMA_VERSION)
        assertThat(detail.resource).isInstanceOf(TemplateResource::class.java)

        val template = detail.resource as TemplateResource
        assertThat(template.key).isEqualTo("hello-world")
        assertThat(template.name).isEqualTo("Hello World")
        assertThat(template.variants).isNotEmpty()
    }

    @Test
    fun `advanced data contract demo contains valid complex examples`() {
        val json = resourceLoader
            .getResource("classpath:epistola/catalogs/fixture/resources/templates/advanced-data-contract.json")
            .contentAsByteArray
        val root = objectMapper.readTree(json)
        val dataModel = root.at("/resource/dataModel") as ObjectNode
        val dataExamples = root.at("/resource/dataExamples")

        assertThat(dataModel.has("\$defs")).isTrue()
        assertThat(dataExamples).hasSize(2)
        dataExamples.forEach { example ->
            val errors = jsonSchemaValidator.validate(dataModel, example.get("data") as ObjectNode)
            assertThat(errors)
                .describedAs("Demo example '%s' must match the advanced schema", example.get("name").asString())
                .isEmpty()
        }
    }

    @Test
    fun `deserialize theme resource detail`() {
        val json = resourceLoader.getResource("classpath:epistola/catalogs/fixture/resources/themes/corporate.json").contentAsByteArray
        val detail = objectMapper.readValue(json, ResourceDetail::class.java)

        assertThat(detail.schemaVersion).isEqualTo(CATALOG_SCHEMA_VERSION)
        assertThat(detail.resource).isInstanceOf(ThemeResource::class.java)

        val theme = detail.resource as ThemeResource
        assertThat(theme.key).isEqualTo("corporate")
        assertThat(theme.name).isEqualTo("Corporate Theme")
        assertThat(theme.documentStyles).isNotEmpty()
    }

    @Test
    fun `deserialize attribute resource detail`() {
        val json = resourceLoader.getResource("classpath:epistola/catalogs/fixture/resources/attributes/language.json").contentAsByteArray
        val detail = objectMapper.readValue(json, ResourceDetail::class.java)

        // Catalog-wide wire version: every detail carries the bundle's
        // schemaVersion, not an independent per-resource number (ADR 0007).
        assertThat(detail.schemaVersion).isEqualTo(CATALOG_SCHEMA_VERSION)
        assertThat(detail.resource).isInstanceOf(AttributeResource::class.java)

        val attr = detail.resource as AttributeResource
        assertThat(attr.key).isEqualTo("language")
        assertThat(attr.allowedValues).isEmpty()
        assertThat(attr.codeListBinding?.catalogKey).isEqualTo("system")
        assertThat(attr.codeListBinding?.key).isEqualTo("iso-639-1")
    }

    @Test
    fun `deserialize stencil resource detail`() {
        val json = resourceLoader.getResource("classpath:epistola/catalogs/fixture/resources/stencils/company-header.json").contentAsByteArray
        val detail = objectMapper.readValue(json, ResourceDetail::class.java)

        assertThat(detail.schemaVersion).isEqualTo(CATALOG_SCHEMA_VERSION)
        assertThat(detail.resource).isInstanceOf(StencilResource::class.java)

        val stencil = detail.resource as StencilResource
        assertThat(stencil.key).isEqualTo("company-header")
        assertThat(stencil.tags).containsExactly("header", "branding")
    }
}
