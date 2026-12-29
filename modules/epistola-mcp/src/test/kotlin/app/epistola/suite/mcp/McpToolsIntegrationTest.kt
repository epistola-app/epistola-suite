// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.graph.CatalogResourceType
import app.epistola.suite.catalog.graph.ResourceAddress
import app.epistola.suite.catalog.relocation.MoveCatalogResources
import app.epistola.suite.catalog.relocation.PreviewCatalogResourceMove
import app.epistola.suite.catalog.relocation.movedTo
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.common.ids.VersionId
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.mcp.tools.CatalogMcpTools
import app.epistola.suite.mcp.tools.PreviewMcpTools
import app.epistola.suite.mcp.tools.TemplateMcpTools
import app.epistola.suite.mediator.MediatorContext
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.EpistolaPrincipal
import app.epistola.suite.security.PlatformRole
import app.epistola.suite.security.SecurityContext
import app.epistola.suite.security.TenantRole
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.CreateVariant
import app.epistola.suite.templates.commands.variants.MarkVariantReady
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.PdfText
import app.epistola.suite.testing.SuppliedRichText
import app.epistola.suite.testing.TestIdHelpers
import app.epistola.suite.testing.default
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testAddress
import app.epistola.template.model.Node
import app.epistola.template.model.Slot
import app.epistola.template.model.TemplateDocument
import app.epistola.template.model.ThemeRef
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.util.Base64
import java.util.UUID

class McpToolsIntegrationTest : IntegrationTestBase() {

    @Autowired
    private lateinit var catalogMcpTools: CatalogMcpTools

    @Autowired
    private lateinit var templateMcpTools: TemplateMcpTools

    @Autowired
    private lateinit var previewMcpTools: PreviewMcpTools

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    /**
     * MCP tools resolve the tenant from the API key via [SecurityContext.current].
     * Tests bind a tenant-scoped principal so the tools see a real tenant.
     */
    private fun <T> runAsApiKey(tenantId: TenantId, block: () -> T): T = MediatorContext.runWithMediator(mediator) {
        val tenantPrincipal = EpistolaPrincipal(
            userId = UserKey.of(UUID.randomUUID()),
            externalId = "apikey-test",
            email = "test@apikey.example",
            displayName = "Test API Key",
            tenantMemberships = mapOf(tenantId.key to TenantRole.entries.toSet()),
            globalRoles = emptySet(),
            platformRoles = setOf(PlatformRole.TENANT_MANAGER),
            currentTenantId = tenantId.key,
        )
        SecurityContext.runWithPrincipal(tenantPrincipal, block)
    }

    @Test
    fun `list_catalogs returns the default catalog for the API key tenant`() {
        val tenant = createTenant("MCP Test Tenant")
        val tenantId = TenantId(tenant.id)

        val catalogs = runAsApiKey(tenantId) { catalogMcpTools.listCatalogs() }

        assertThat(catalogs).isNotEmpty
        assertThat(catalogs.map { it.id }).contains("default")
    }

    @Test
    fun `list_templates returns templates seeded in the tenant`() {
        val tenant = createTenant("MCP Templates Tenant")
        val tenantId = TenantId(tenant.id)
        val templateKey = withMediator {
            val id = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(tenantId))
            CreateDocumentTemplate(id = id, name = "Welcome letter", catalogVersion = null).execute()
            id.key
        }

        val templates = runAsApiKey(tenantId) {
            templateMcpTools.listTemplates(catalogId = "default", search = null)
        }

        assertThat(templates).hasSize(1)
        assertThat(templates[0].id).isEqualTo(templateKey.value)
        assertThat(templates[0].name).isEqualTo("Welcome letter")
    }

    @Test
    fun `get_template returns metadata for an existing template`() {
        val tenant = createTenant("MCP Get Template Tenant")
        val tenantId = TenantId(tenant.id)
        val templateKey = withMediator {
            val id = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(tenantId))
            CreateDocumentTemplate(id = id, name = "Invoice", catalogVersion = null).execute()
            id.key
        }

        val info = runAsApiKey(tenantId) {
            templateMcpTools.getTemplate(catalogId = "default", templateId = templateKey.value)
        }

        assertThat(info).isNotNull
        assertThat(info!!.id).isEqualTo(templateKey.value)
        assertThat(info.name).isEqualTo("Invoice")
        assertThat(info.catalogId).isEqualTo("default")
    }

    @Test
    fun `get_template at its pre-move address finds nothing, a move leaves nothing behind`() {
        val tenant = createTenant("MCP moved template")
        val tenantId = TenantId(tenant.id)
        val templateKey = TestIdHelpers.nextTemplateId()
        withMediator {
            CreateCatalog(tenant.id, CatalogKey.of("shared"), "Shared").execute()
            CreateDocumentTemplate(TemplateId(templateKey, CatalogId.default(tenantId)), "Moved", catalogVersion = null).execute()
            val relocation = testAddress(tenant.id, CatalogResourceType.TEMPLATE, CatalogKey.DEFAULT.value, templateKey.value).movedTo(CatalogKey.of("shared"))
            val preview = PreviewCatalogResourceMove(tenant.id, listOf(relocation), catalogVersion = null).query()
            MoveCatalogResources(tenant.id, listOf(relocation), preview.planFingerprint, catalogVersion = null).execute()
        }

        val atOld = runAsApiKey(tenantId) { templateMcpTools.getTemplate(catalogId = "default", templateId = templateKey.value) }
        val atNew = runAsApiKey(tenantId) { templateMcpTools.getTemplate(catalogId = "shared", templateId = templateKey.value) }

        assertThat(atOld).isNull()
        assertThat(atNew!!.catalogId).isEqualTo("shared")
    }

    @Test
    fun `analyze_template_data reports the missing and invalid fields of the released template`() {
        val tenant = createTenant("MCP Analyze Tenant")
        val tenantId = TenantId(tenant.id)

        val templateKey = withMediator {
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(tenantId))
            CreateDocumentTemplate(id = templateId, name = "Invoice", catalogVersion = null).execute()
            UpdateDataContract(
                templateId = templateId,
                dataModel = objectMapper.readTree(
                    """{"type":"object","properties":{"name":{"type":"string"},"amount":{"type":"number"}},"required":["name","amount"]}""",
                ) as ObjectNode,
                dataExamples = listOf(
                    DataExample(UUID.randomUUID().toString(), "default", objectMapper.readTree("""{"name":"Ada","amount":1}""") as ObjectNode),
                ),
                catalogVersion = null,
            ).execute()
            val variantId = VariantId(VariantKey.INITIAL, templateId)
            UpdateVariantContent(variantId = variantId, templateModel = simpleTemplateDocument(), catalogVersion = null).execute()
            MarkVariantReady(variantId, catalogVersion = null).execute()
            // Analysis checks data against the release preview would render, so the catalog is released.
            mediator.releaseNext(templateId.catalogId)
            templateId.key
        }

        val analysis = runAsApiKey(tenantId) {
            previewMcpTools.analyzeTemplateData(
                catalogId = "default",
                templateId = templateKey.value,
                variantId = null,
                releaseVersion = null,
                environmentId = null,
                data = """{"amount":"ten"}""",
            )
        }

        assertThat(analysis.valid).isFalse()
        assertThat(analysis.missingFields.map { it.path to it.required }).containsExactly("/name" to true)
        assertThat(analysis.invalidFields.map { it.path to it.keyword }).containsExactly("/amount" to "type")
        val json = objectMapper.readTree(objectMapper.writeValueAsString(analysis))
        assertThat(json.at("/missingFields/0/schema/type").asString()).isEqualTo("string")
    }

    @Test
    fun `preview_document prints rich text the caller supplies as typed, not as an expression`() {
        val tenant = createTenant("MCP Supplied Rich Text Tenant")
        val tenantId = TenantId(tenant.id)

        val templateKey = withMediator {
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(tenantId))
            CreateDocumentTemplate(id = templateId, name = "Supplied", catalogVersion = null).execute()
            UpdateDataContract(
                templateId = templateId,
                dataModel = objectMapper.readTree(SuppliedRichText.CONTRACT) as ObjectNode,
                dataExamples = listOf(
                    DataExample(UUID.randomUUID().toString(), "default", objectMapper.readTree(SuppliedRichText.DATA) as ObjectNode),
                ),
                catalogVersion = null,
            ).execute()
            val variantId = VariantId(VariantKey.INITIAL, templateId)
            UpdateVariantContent(variantId = variantId, templateModel = SuppliedRichText.template(), catalogVersion = null).execute()
            MarkVariantReady(variantId, catalogVersion = null).execute()
            mediator.releaseNext(templateId.catalogId)
            templateId.key
        }

        val preview = runAsApiKey(tenantId) {
            previewMcpTools.previewDocument(
                catalogId = "default",
                templateId = templateKey.value,
                variantId = null,
                workingCopy = null,
                releaseVersion = null,
                environmentId = null,
                data = SuppliedRichText.DATA,
            )
        }

        assertThat(PdfText.of(Base64.getDecoder().decode(preview.data)))
            .describedAs("the supplied text, rendered")
            .doesNotContain(SuppliedRichText.SECRET)
            .contains(SuppliedRichText.EXPECTED)
    }

    @Test
    fun `get_template_content returns editor context for a variant`() {
        val tenant = createTenant("MCP Editor Context Tenant")
        val tenantId = TenantId(tenant.id)

        // Seed: template + variant + content + contract with example
        val (templateKey, variantKey) = withMediator {
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(tenantId))
            CreateDocumentTemplate(id = templateId, name = "Letter", catalogVersion = null).execute()

            val variantId = VariantId(TestIdHelpers.nextVariantId(), templateId)
            CreateVariant(
                id = variantId,
                title = "English",
                description = null,
                attributes = emptyMap(),
                catalogVersion = null,
            ).execute()

            UpdateVariantContent(
                variantId = variantId,
                templateModel = simpleTemplateDocument(),
                catalogVersion = null,
            ).execute()

            UpdateDataContract(
                templateId = templateId,
                dataModel = objectMapper.readTree("""{"type":"object","properties":{"name":{"type":"string"}}}""") as ObjectNode,
                dataExamples = listOf(
                    DataExample(
                        id = UUID.randomUUID().toString(),
                        name = "default",
                        data = objectMapper.readTree("""{"name":"World"}""") as ObjectNode,
                    ),
                ),
                forceUpdate = true,
                catalogVersion = null,
            ).execute()

            templateId.key to variantId.key
        }

        val content = runAsApiKey(tenantId) {
            templateMcpTools.getTemplateContent(
                catalogId = "default",
                templateId = templateKey.value,
                variantId = variantKey.value,
            )
        }

        assertThat(content).isNotNull
        assertThat(content!!.templateName).isEqualTo("Letter")
        assertThat(content.variantAttributes).isEmpty()
        assertThat(content.dataExamples).hasSize(1)
        assertThat(content.dataExamples[0].name).isEqualTo("default")
        assertThat(content.dataModel).isNotNull
    }

    @Test
    fun `get_template_content returns the contract and examples as stored, data type references kept`() {
        val tenant = createTenant("MCP Data Type Content Tenant")
        val tenantId = TenantId(tenant.id)
        val contract = """{"type":"object","properties":{"to":{"${'$'}ref":"epistola:dataType/address"}}}"""
        val example = """{"to":{"${'$'}epistolaExample":"epistola:dataType/address#home"}}"""
        val (templateKey, variantKey) = withMediator {
            CreateDataType(
                DataTypeId(DataTypeKey.of("address"), CatalogId.default(tenantId)),
                "Address",
                schema = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string"))),
                dataExamples = listOf(DataTypeExampleEntry("home", "Home", mapOf("city" to "Utrecht"))),
                catalogVersion = null,
            ).execute()
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(tenantId))
            CreateDocumentTemplate(id = templateId, name = "Letter", catalogVersion = null).execute()
            val variantId = VariantId(TestIdHelpers.nextVariantId(), templateId)
            CreateVariant(id = variantId, title = "English", description = null, attributes = emptyMap(), catalogVersion = null).execute()
            UpdateDataContract(
                templateId = templateId,
                dataModel = objectMapper.readTree(contract) as ObjectNode,
                dataExamples = listOf(DataExample(id = "home", name = "home", data = objectMapper.readTree(example) as ObjectNode)),
                catalogVersion = null,
            ).execute()
            templateId.key to variantId.key
        }

        val content = runAsApiKey(tenantId) {
            templateMcpTools.getTemplateContent(catalogId = "default", templateId = templateKey.value, variantId = variantKey.value)
        }!!

        assertThat(objectMapper.valueToTree<ObjectNode>(content.dataModel)).isEqualTo(objectMapper.readTree(contract))
        assertThat(objectMapper.valueToTree<ObjectNode>(content.dataExamples.single().data)).isEqualTo(objectMapper.readTree(example))
    }

    @Test
    fun `tools refuse to operate when the principal has no tenant`() {
        val tenant = createTenant("MCP No-Tenant Tenant")
        val tenantId = TenantId(tenant.id)
        withMediator {
            val templateId = TemplateId(TestIdHelpers.nextTemplateId(), CatalogId.default(tenantId))
            CreateDocumentTemplate(id = templateId, name = "Invisible", catalogVersion = null).execute()
        }

        // Bind a principal with currentTenantId = null
        val rootlessPrincipal = EpistolaPrincipal(
            userId = UserKey.of(UUID.randomUUID()),
            externalId = "no-tenant",
            email = "no-tenant@example.com",
            displayName = "No Tenant",
            tenantMemberships = emptyMap(),
            currentTenantId = null,
        )

        val ex = runCatching {
            MediatorContext.runWithMediator(mediator) {
                SecurityContext.runWithPrincipal(rootlessPrincipal) {
                    catalogMcpTools.listCatalogs()
                }
            }
        }.exceptionOrNull()

        assertThat(ex).isNotNull
        assertThat(ex).hasMessageContaining("no tenant scope")
    }

    private fun simpleTemplateDocument(): TemplateDocument = TemplateDocument(
        modelVersion = 1,
        root = "root",
        nodes = mapOf(
            "root" to Node(id = "root", type = "root", slots = listOf("slot-root")),
            "text1" to Node(
                id = "text1",
                type = "text",
                slots = emptyList(),
                props = mapOf("content" to richText("Hello {{name}}")),
            ),
        ),
        slots = mapOf(
            "slot-root" to Slot(id = "slot-root", nodeId = "root", name = "children", children = listOf("text1")),
        ),
        themeRef = ThemeRef.Inherit,
    )

    private fun richText(text: String): Map<String, Any?> = mapOf(
        "type" to "doc",
        "content" to listOf(
            mapOf(
                "type" to "paragraph",
                "content" to listOf(mapOf("type" to "text", "text" to text)),
            ),
        ),
    )
}
