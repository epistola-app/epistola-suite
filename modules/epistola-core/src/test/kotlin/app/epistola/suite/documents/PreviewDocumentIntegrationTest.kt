// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents

import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.EnvironmentId
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VersionId
import app.epistola.suite.documents.NoReleaseDeployedException
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.documents.queries.PreviewOutcome
import app.epistola.suite.documents.queries.PreviewVariant
import app.epistola.suite.environments.commands.CreateEnvironment
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.validation.TemplateDataInvalidException
import app.epistola.suite.testing.DocumentSetup
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.default
import app.epistola.suite.testing.deployLatestRelease
import app.epistola.suite.testing.rewriteStoredModel
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

@Timeout(30)
class PreviewDocumentIntegrationTest : IntegrationTestBase() {

    @Autowired
    private lateinit var jdbi: Jdbi

    @Autowired
    private lateinit var templates: app.epistola.suite.templates.TemplateStore

    private val objectMapper = ObjectMapper()

    private fun emptyData(): ObjectNode = objectMapper.createObjectNode()

    /**
     * Whether the PDF declares PDF/A conformance. The PDF/A XMP metadata packet
     * (carrying the `pdfaid` namespace) is written as an uncompressed stream, so it
     * is detectable in the raw bytes without an iText dependency on this classpath.
     */
    private fun isPdfA(pdfBytes: ByteArray): Boolean = String(pdfBytes, Charsets.ISO_8859_1).contains("pdfaid")

    @Nested
    inner class FreshTemplatePreviewTests {
        @Test
        fun `preview works on freshly created template without any edits`() {
            // Mimics: create template → open editor → click preview
            val tenant = createTenant("Fresh Preview Tenant")
            val tenantId = TenantId(tenant.id)
            val catalogId = CatalogId.default(tenantId)
            val templateId = TemplateId(app.epistola.suite.common.ids.TemplateKey.of("fresh-preview"), catalogId)

            withMediator {
                app.epistola.suite.templates.commands.CreateDocumentTemplate(
                    id = templateId,
                    name = "Fresh Template",
                    catalogVersion = null,
                ).execute()
            }

            // Preview the default variant's draft — no contract edits, no version edits
            val defaultVariantId = app.epistola.suite.common.ids.VariantKey.INITIAL
            val pdfBytes = withMediator {
                PreviewVariant(
                    catalog = testCatalog(tenant.id, app.epistola.suite.common.ids.CatalogKey.DEFAULT),
                    templateId = templateId.key,
                    variantId = defaultVariantId,
                    data = emptyData(),
                    catalogVersion = null,
                ).query()
            }

            assertThat(pdfBytes).isNotEmpty()
        }

        @Test
        fun `previewing a model of one's own needs permission to edit the template, viewing the saved one does not`() {
            val tenant = createTenant("Live Model Preview Tenant")
            val templateId = TemplateId(app.epistola.suite.common.ids.TemplateKey.of("live-preview"), CatalogId.default(TenantId(tenant.id)))
            withMediator {
                app.epistola.suite.templates.commands.CreateDocumentTemplate(id = templateId, name = "Live Template", catalogVersion = null).execute()
            }
            fun member(id: String, vararg roles: app.epistola.suite.security.TenantRole) = app.epistola.suite.security.EpistolaPrincipal(
                userId = app.epistola.suite.common.ids.UserKey.of(id),
                externalId = "preview-$id",
                email = "preview-$id@example.com",
                displayName = "Preview $id",
                tenantMemberships = mapOf(tenant.id to roles.toSet()),
                currentTenantId = null,
            )
            val viewer = member("00000000-0000-0000-0000-0000000000b1", app.epistola.suite.security.TenantRole.CONTENT_VIEWER)
            val author = member("00000000-0000-0000-0000-0000000000b2", app.epistola.suite.security.TenantRole.CONTENT_VIEWER, app.epistola.suite.security.TenantRole.CONTENT_AUTHOR)
            fun preview(model: app.epistola.template.model.TemplateDocument?) = PreviewVariant(
                catalog = testCatalog(tenant.id, CatalogKey.DEFAULT),
                templateId = templateId.key,
                variantId = app.epistola.suite.common.ids.VariantKey.INITIAL,
                data = emptyData(),
                templateModel = model,
                catalogVersion = null,
            ).query()

            assertThat(runAs(viewer) { preview(null) }).`as`("the saved model").isNotEmpty()
            assertThatThrownBy { runAs(viewer) { preview(TestTemplateBuilder.buildMinimal()) } }
                .isInstanceOf(app.epistola.suite.security.PermissionDeniedException::class.java)
                .extracting { (it as app.epistola.suite.security.PermissionDeniedException).permission }
                .isEqualTo(app.epistola.suite.security.Permission.TEMPLATE_EDIT)
            assertThat(runAs(author) { preview(TestTemplateBuilder.buildMinimal()) }).isNotEmpty()
        }

        @Test
        fun `whoever may view a template may preview it, without permission to generate documents`() {
            val tenant = createTenant("Viewer Preview Tenant")
            val templateId = TemplateId(app.epistola.suite.common.ids.TemplateKey.of("viewer-preview"), CatalogId.default(TenantId(tenant.id)))
            withMediator {
                app.epistola.suite.templates.commands.CreateDocumentTemplate(id = templateId, name = "Viewer Template", catalogVersion = null).execute()
            }
            val viewer = app.epistola.suite.security.EpistolaPrincipal(
                userId = app.epistola.suite.common.ids.UserKey.of("00000000-0000-0000-0000-0000000000a1"),
                externalId = "preview-viewer",
                email = "preview-viewer@example.com",
                displayName = "Preview Viewer",
                tenantMemberships = mapOf(tenant.id to setOf(app.epistola.suite.security.TenantRole.CONTENT_VIEWER)),
                currentTenantId = null,
            )

            val pdfBytes = runAs(viewer) {
                PreviewVariant(
                    catalog = testCatalog(tenant.id, CatalogKey.DEFAULT),
                    templateId = templateId.key,
                    variantId = app.epistola.suite.common.ids.VariantKey.INITIAL,
                    data = emptyData(),
                    catalogVersion = null,
                ).query()
            }

            assertThat(pdfBytes).isNotEmpty()
        }
    }

    @Nested
    inner class PreviewVariantTests {

        @Test
        fun `preview draft returns PDF bytes`() = scenario {
            given {
                val tenant = tenant("Test Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Test Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "Test Template")
                val version = version(compositeVariantId, templateModel)
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                query(
                    PreviewVariant(
                        catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                        templateId = setup.template.id,
                        variantId = setup.variant.id,
                        data = emptyData(),
                        catalogVersion = null,
                    ),
                )
            }.then { _, pdfBytes ->
                assertThat(pdfBytes).isNotEmpty()
                // PDF magic bytes: %PDF
                assertThat(pdfBytes[0]).isEqualTo(0x25.toByte()) // %
                assertThat(pdfBytes[1]).isEqualTo(0x50.toByte()) // P
                assertThat(pdfBytes[2]).isEqualTo(0x44.toByte()) // D
                assertThat(pdfBytes[3]).isEqualTo(0x46.toByte()) // F
            }
        }

        @Test
        fun `preview honours the template PDF-A setting so it matches the final document`() = scenario {
            given {
                // DocumentTemplate defaults to pdfaEnabled = true, so the preview must
                // render PDF/A (embedded fonts) — same as the final/batch path. Before
                // the fix the preview hardcoded non-PDF/A, using a different (Helvetica)
                // font with different metrics, which paginated differently from the final.
                val tenant = tenant("Pdfa Preview Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Pdfa Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "Pdfa Template")
                val version = version(compositeVariantId, templateModel)
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                query(
                    PreviewVariant(
                        catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                        templateId = setup.template.id,
                        variantId = setup.variant.id,
                        data = emptyData(),
                        catalogVersion = null,
                    ),
                )
            }.then { _, pdfBytes ->
                assertThat(isPdfA(pdfBytes))
                    .withFailMessage("preview of a pdfaEnabled template must be PDF/A to match the final output")
                    .isTrue()
            }
        }

        @Test
        fun `preview draft with live template model`() = scenario {
            given {
                val tenant = tenant("Test Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Test Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "Test Template")
                val version = version(compositeVariantId, templateModel)
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                val liveModel = TestTemplateBuilder.buildMinimal(name = "Live Preview Model")
                query(
                    PreviewVariant(
                        catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                        templateId = setup.template.id,
                        variantId = setup.variant.id,
                        data = emptyData(),
                        templateModel = liveModel,
                        catalogVersion = null,
                    ),
                )
            }.then { _, pdfBytes ->
                assertThat(pdfBytes).isNotEmpty()
                assertThat(pdfBytes[0]).isEqualTo(0x25.toByte()) // %PDF
            }
        }

        @Test
        fun `preview rejects an invalid live template model before rendering`() = scenario {
            given {
                val tenant = tenant("Invalid Live Preview Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Invalid Live Preview")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "Stored Model")
                val version = version(compositeVariantId, templateModel)
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                setup
            }.then { setup, _ ->
                val invalidLiveModel = TestTemplateBuilder.buildMinimal(name = "Invalid Live Model")
                    .copy(root = "missing-root")

                assertThatThrownBy {
                    query(
                        PreviewVariant(
                            catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                            templateId = setup.template.id,
                            variantId = setup.variant.id,
                            data = emptyData(),
                            templateModel = invalidLiveModel,
                            catalogVersion = null,
                        ),
                    )
                }
                    .isInstanceOfSatisfying(ValidationException::class.java) {
                        assertThat(it.field).isEqualTo("templateModel.root")
                    }
            }
        }

        @Test
        fun `preview rejects an invalid persisted model before rendering`() = scenario {
            given {
                val tenant = tenant("Invalid Persisted Preview Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Invalid Persisted Preview")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "Persisted Model")
                val version = version(compositeVariantId, templateModel)
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                templates.rewriteStoredModel(jdbi, tools.jackson.databind.json.JsonMapper.builder().build(), VariantId(setup.variant.id, TemplateId(setup.template.id, testCatalog(setup.tenant.id, CatalogKey.DEFAULT)))) { model ->
                    model.put("root", "missing-root")
                }
                setup
            }.then { setup, _ ->
                assertThatThrownBy {
                    query(
                        PreviewVariant(
                            catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                            templateId = setup.template.id,
                            variantId = setup.variant.id,
                            data = emptyData(),
                            catalogVersion = null,
                        ),
                    )
                }
                    .isInstanceOfSatisfying(ValidationException::class.java) {
                        assertThat(it.field).isEqualTo("templateModel.root")
                    }
            }
        }

        @Test
        fun `preview draft throws when no draft exists`() {
            val tenant = createTenant("Test Tenant")
            withAuthentication {
                assertThatThrownBy {
                    mediator.query(
                        PreviewVariant(
                            catalog = testCatalog(tenant.id, CatalogKey.DEFAULT),
                            templateId = app.epistola.suite.common.ids.TemplateKey.of("nonexistent"),
                            variantId = app.epistola.suite.common.ids.VariantKey.of("nonexistent"),
                            data = emptyData(),
                            catalogVersion = null,
                        ),
                    )
                }.isInstanceOf(IllegalStateException::class.java)
            }
        }

        @Test
        fun `preview draft validates data against schema`() = scenario {
            given {
                val tenant = tenant("Test Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Test Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "Test Template")
                val version = version(compositeVariantId, templateModel)

                // Add schema that requires 'name' field via contract version
                app.epistola.suite.templates.contracts.commands.UpdateDataContract(
                    templateId = compositeTemplateId,
                    dataModel = objectMapper.readValue(
                        """{"type": "object", "properties": {"name": {"type": "string"}}, "required": ["name"]}""",
                        tools.jackson.databind.node.ObjectNode::class.java,
                    ),
                    dataExamples = listOf(
                        app.epistola.suite.templates.model.DataExample(
                            "example-1",
                            "Example 1",
                            objectMapper.createObjectNode().put("name", "Ada"),
                        ),
                    ),
                    catalogVersion = null,
                ).execute()
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                setup
            }.then { setup, _ ->
                // Empty data should fail validation (missing required 'name')
                assertThatThrownBy {
                    query(
                        PreviewVariant(
                            catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                            templateId = setup.template.id,
                            variantId = setup.variant.id,
                            data = emptyData(),
                            catalogVersion = null,
                        ),
                    )
                }.isInstanceOf(IllegalArgumentException::class.java)
                    .hasMessageContaining("Data validation failed")
                    .hasMessageContaining("name")
            }
        }

        @Test
        fun `preview fills a field the caller omitted from the contract's default`() = scenario {
            given {
                val tenant = tenant("Test Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Test Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "Test Template")
                val version = version(compositeVariantId, templateModel)

                app.epistola.suite.templates.contracts.commands.UpdateDataContract(
                    templateId = compositeTemplateId,
                    dataModel = objectMapper.readValue(
                        """
                        {"type": "object", "properties": {"discount": {"type": "integer", "default": 0}}, "required": ["discount"]}
                        """.trimIndent(),
                        tools.jackson.databind.node.ObjectNode::class.java,
                    ),
                    dataExamples = listOf(
                        app.epistola.suite.templates.model.DataExample(
                            "example-1",
                            "Example 1",
                            objectMapper.createObjectNode().put("discount", 5),
                        ),
                    ),
                    catalogVersion = null,
                ).execute()
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                setup
            }.then { setup, _ ->
                // Omitting 'discount' would normally fail validation (it's required),
                // but its schema default fills the gap before validation runs.
                val pdf = query(
                    PreviewVariant(
                        catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                        templateId = setup.template.id,
                        variantId = setup.variant.id,
                        data = emptyData(),
                        catalogVersion = null,
                    ),
                )
                assertThat(pdf).isNotEmpty()
            }
        }

        @Test
        fun `preview rejects rich-text data that violates the registered ref schema`() = scenario {
            given {
                val tenant = tenant("RichText Validation Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "RichText Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "RichText Template")
                val version = version(compositeVariantId, templateModel)

                // Contract declares `greeting` as a richTextInline value (single paragraph).
                app.epistola.suite.templates.contracts.commands.UpdateDataContract(
                    templateId = compositeTemplateId,
                    dataModel = objectMapper.readValue(
                        """
                        {
                          "type": "object",
                          "properties": {
                            "greeting": { "${"$"}ref": "https://epistola.app/schemas/richtext-inline-v1.json" }
                          }
                        }
                        """.trimIndent(),
                        tools.jackson.databind.node.ObjectNode::class.java,
                    ),
                    catalogVersion = null,
                ).execute()
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                setup
            }.then { setup, _ ->
                // A multi-paragraph doc violates the inline single-paragraph constraint.
                val multiParagraphDoc = objectMapper.readValue(
                    """
                    {
                      "greeting": {
                        "type": "doc",
                        "content": [
                          { "type": "paragraph", "content": [{ "type": "text", "text": "first" }] },
                          { "type": "paragraph", "content": [{ "type": "text", "text": "second" }] }
                        ]
                      }
                    }
                    """.trimIndent(),
                    tools.jackson.databind.node.ObjectNode::class.java,
                )
                assertThatThrownBy {
                    query(
                        PreviewVariant(
                            catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                            templateId = setup.template.id,
                            variantId = setup.variant.id,
                            data = multiParagraphDoc,
                            catalogVersion = null,
                        ),
                    )
                }.isInstanceOf(IllegalArgumentException::class.java)
                    .hasMessageContaining("Data validation failed")
                    .hasMessageContaining("greeting")
            }
        }

        @Test
        fun `preview renders a richTextVariable node bound to a richTextBlock contract field`() = scenario {
            given {
                val tenant = tenant("RichText Variable Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "RichText Variable Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)

                // Template: root → richTextVariable bound to "bio"
                val rootId = "root-rtv"
                val rootSlot = "root-slot-rtv"
                val rtvId = "rtv-1"
                val templateModel = app.epistola.template.model.TemplateDocument(
                    modelVersion = 1,
                    root = rootId,
                    nodes = mapOf(
                        rootId to app.epistola.template.model.Node(
                            id = rootId,
                            type = "root",
                            slots = listOf(rootSlot),
                        ),
                        rtvId to app.epistola.template.model.Node(
                            id = rtvId,
                            type = "richTextVariable",
                            slots = emptyList(),
                            props = mapOf("binding" to "bio"),
                        ),
                    ),
                    slots = mapOf(
                        rootSlot to app.epistola.template.model.Slot(
                            id = rootSlot,
                            nodeId = rootId,
                            name = "children",
                            children = listOf(rtvId),
                        ),
                    ),
                    themeRef = app.epistola.template.model.ThemeRef.Inherit,
                )
                val version = version(compositeVariantId, templateModel)

                // Contract: bio is a richTextBlock value.
                app.epistola.suite.templates.contracts.commands.UpdateDataContract(
                    templateId = compositeTemplateId,
                    dataModel = objectMapper.readValue(
                        """
                            {
                              "type": "object",
                              "properties": {
                                "bio": { "${"$"}ref": "https://epistola.app/schemas/richtext-block-v1.json" }
                              }
                            }
                        """.trimIndent(),
                        tools.jackson.databind.node.ObjectNode::class.java,
                    ),
                    catalogVersion = null,
                ).execute()
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                val data = objectMapper.readValue(
                    """
                        {
                          "bio": {
                            "type": "doc",
                            "content": [
                              {
                                "type": "paragraph",
                                "content": [
                                  { "type": "text", "text": "Founded in " },
                                  { "type": "text", "text": "1999", "marks": [{ "type": "strong" }] }
                                ]
                              },
                              {
                                "type": "bullet_list",
                                "content": [
                                  {
                                    "type": "list_item",
                                    "content": [
                                      {
                                        "type": "paragraph",
                                        "content": [{ "type": "text", "text": "Quality" }]
                                      }
                                    ]
                                  }
                                ]
                              }
                            ]
                          }
                        }
                    """.trimIndent(),
                    tools.jackson.databind.node.ObjectNode::class.java,
                )
                query(
                    PreviewVariant(
                        catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                        templateId = setup.template.id,
                        variantId = setup.variant.id,
                        data = data,
                        catalogVersion = null,
                    ),
                )
            }.then { _, pdfBytes ->
                // PDF rendered through DirectPdfRenderer + RichTextVariableRenderer.
                // Structural check: non-empty %PDF-marker'd byte stream, larger than
                // the empty-content baseline so we know the rendered block landed.
                assertThat(pdfBytes).isNotEmpty()
                assertThat(String(pdfBytes.copyOfRange(0, 4))).isEqualTo("%PDF")
                assertThat(pdfBytes.size).isGreaterThan(1000)
            }
        }
    }

    @Nested
    inner class PreviewDocumentTests {

        @Test
        fun `preview published version returns PDF bytes`() = scenario {
            given {
                val tenant = tenant("Test Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Test Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "Test Template")
                val version = released(compositeVariantId, templateModel)
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                query(
                    PreviewDocument(
                        catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                        templateId = setup.template.id,
                        variantId = setup.variant.id,
                        data = emptyData(),
                        catalogVersion = null,
                    ),
                )
            }.then { _, outcome ->
                assertThat((outcome as PreviewOutcome.Rendered).pdf).isNotEmpty()
                assertThat(outcome.pdf[0]).isEqualTo(0x25.toByte()) // %PDF
            }
        }

        @Test
        fun `preview refuses a release the catalog does not have`() = scenario {
            given {
                val tenant = tenant("Test Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Test Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "Test Template")
                val version = released(compositeVariantId, templateModel)
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                setup
            }.then { setup, _ ->
                assertThatThrownBy {
                    query(
                        PreviewDocument(
                            catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                            templateId = setup.template.id,
                            variantId = setup.variant.id,
                            releaseVersion = "9.9.9",
                            data = emptyData(),
                            catalogVersion = null,
                        ),
                    )
                }.isInstanceOf(app.epistola.suite.documents.ReleaseNotFoundException::class.java)
                    .hasMessageContaining("9.9.9")
            }
        }

        @Test
        fun `preview reports an environment serving no release as a client-facing domain error`() = scenario {
            given {
                val tenant = tenant("Test Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Test Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "Test Template")
                val version = released(compositeVariantId, templateModel)
                // The environment exists but serves no release of the catalog.
                CreateEnvironment(id = EnvironmentId(EnvironmentKey.of("production"), tenantId), name = "Production").execute()
                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                setup
            }.then { setup, _ ->
                val production = EnvironmentKey.of("production")

                val error = assertThrows<NoReleaseDeployedException> {
                    query(
                        PreviewDocument(
                            catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                            templateId = setup.template.id,
                            variantId = setup.variant.id,
                            environmentId = production,
                            data = emptyData(),
                            catalogVersion = null,
                        ),
                    )
                }

                assertThat(error.tenantKey).isEqualTo(setup.tenant.id)
                assertThat(error.catalogKey).isEqualTo(CatalogKey.DEFAULT)
                assertThat(error.environmentKey).isEqualTo(production)
            }
        }

        @Test
        fun `preview validates data against schema`() = scenario {
            given {
                val tenant = tenant("Test Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Test Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val templateModel = TestTemplateBuilder.buildMinimal(name = "Test Template")
                val version = version(compositeVariantId, templateModel)

                // Add schema that requires 'name' field via contract version and publish
                app.epistola.suite.templates.contracts.commands.UpdateDataContract(
                    templateId = compositeTemplateId,
                    dataModel = objectMapper.readValue(
                        """{"type": "object", "properties": {"name": {"type": "string"}}, "required": ["name"]}""",
                        tools.jackson.databind.node.ObjectNode::class.java,
                    ),
                    dataExamples = listOf(
                        app.epistola.suite.templates.model.DataExample(
                            "example-1",
                            "Example 1",
                            objectMapper.createObjectNode().put("name", "Ada"),
                        ),
                    ),
                    catalogVersion = null,
                ).execute()

                DocumentSetup(tenant, template, variant, version)
            }.whenever { setup ->
                setup
            }.then { setup, _ ->
                // Use PreviewVariant instead of PreviewDocument to test schema validation
                // PreviewVariant uses the latest contract directly (not via version FK)
                assertThatThrownBy {
                    query(
                        PreviewVariant(
                            catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                            templateId = setup.template.id,
                            variantId = setup.variant.id,
                            data = emptyData(),
                            catalogVersion = null,
                        ),
                    )
                }.isInstanceOf(IllegalArgumentException::class.java)
                    .hasMessageContaining("Data validation failed")
            }
        }

        @Test
        fun `preview for an environment validates data against the activated version's contract`() = scenario {
            given {
                val tenant = tenant("Test Tenant")
                val tenantId = TenantId(tenant.id)
                val template = template(tenant.id, "Test Template")
                val compositeTemplateId = TemplateId(template.id, CatalogId.default(tenantId))
                app.epistola.suite.templates.contracts.commands.UpdateDataContract(
                    templateId = compositeTemplateId,
                    dataModel = objectMapper.readValue(
                        """{"type": "object", "properties": {"name": {"type": "string"}}, "required": ["name"]}""",
                        ObjectNode::class.java,
                    ),
                    dataExamples = listOf(
                        app.epistola.suite.templates.model.DataExample(
                            "example-1",
                            "Example 1",
                            objectMapper.createObjectNode().put("name", "Ada"),
                        ),
                    ),
                    catalogVersion = null,
                ).execute()
                val variant = variant(compositeTemplateId, "Default")
                val compositeVariantId = VariantId(variant.id, compositeTemplateId)
                val version = released(compositeVariantId, TestTemplateBuilder.buildMinimal(name = "Test Template"))
                val environmentId = EnvironmentId(TestIdHelpers.nextEnvironmentId(), tenantId)
                CreateEnvironment(id = environmentId, name = "Production").execute()
                mediator.deployLatestRelease(environmentId, compositeTemplateId.catalogId)
                DocumentSetup(tenant, template, variant, version) to environmentId.key
            }.whenever { it }
                .then { (setup, environmentKey), _ ->
                    // Non-empty data, so the preview doesn't fall back to the contract's example.
                    val error = assertThrows<TemplateDataInvalidException> {
                        query(
                            PreviewDocument(
                                catalog = testCatalog(setup.tenant.id, CatalogKey.DEFAULT),
                                templateId = setup.template.id,
                                variantId = setup.variant.id,
                                environmentId = environmentKey,
                                data = objectMapper.createObjectNode().put("other", "value"),
                                catalogVersion = null,
                            ),
                        )
                    }
                    assertThat(error).hasMessageContaining("Data validation failed").hasMessageContaining("name")
                }
        }
    }
}
