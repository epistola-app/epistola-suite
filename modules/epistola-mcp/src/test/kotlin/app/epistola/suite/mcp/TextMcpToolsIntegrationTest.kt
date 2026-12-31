// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mcp

import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mcp.tools.DataContractMcpTools
import app.epistola.suite.mcp.tools.DataTypeMcpTools
import app.epistola.suite.mcp.tools.TemplateMcpTools
import app.epistola.suite.mcp.tools.TextMcpTools
import app.epistola.suite.mediator.execute
import app.epistola.suite.security.EpistolaPrincipal
import app.epistola.suite.security.TenantRole
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/**
 * The MCP standard text tools (ADR 0059, docs/standard-texts.md, alpha): refused while the feature is
 * off; a text on a data type is created with wording per language, changed keeping what an update
 * leaves out, and listed; and a data contract offers it by tag from a rich-text field.
 */
class TextMcpToolsIntegrationTest : IntegrationTestBase() {

    @Autowired private lateinit var textTools: TextMcpTools

    @Autowired private lateinit var contractTools: DataContractMcpTools

    @Autowired private lateinit var dataTypeTools: DataTypeMcpTools

    @Autowired private lateinit var templateTools: TemplateMcpTools

    private fun doc(words: String) = """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"$words"},{"type":"field","attrs":{"id":"applicant"}}]}]}"""

    private val alternatives = """[{"attributes":{"system.locale":"nl"},"content":${doc("Beste ")}},{"attributes":{"system.locale":"en"},"content":${doc("Dear ")}}]"""

    private val roles = """{"case":{"label":"The case","type":{"${'$'}ref":"epistola:dataType/case"}}}"""

    private fun placeholders(expression: String) = """[{"id":"applicant","label":"Applicant","role":"case","expression":"$expression"}]"""

    /** Like the API-key filter: a tenant-scoped service principal whose `users` row exists, as a write records who made it. */
    private fun <T> runAsApiKey(tenantId: TenantId, block: () -> T): T = UUID.randomUUID().let { keyId ->
        runAs(
            EpistolaPrincipal(
                userId = UserKey.of(keyId),
                externalId = "apikey:$keyId",
                email = "apikey-$keyId@npa.epistola",
                displayName = "Test API Key",
                tenantMemberships = mapOf(tenantId.key to TenantRole.entries.toSet()),
                globalRoles = emptySet(),
                platformRoles = emptySet(),
                currentTenantId = tenantId.key,
            ),
            block,
        )
    }

    @Test
    fun `the tools are refused while standard texts are off`() {
        val tenantId = TenantId(createTenant("MCP Texts Off").id)
        runAsApiKey(tenantId) {
            assertThatThrownBy { textTools.listTexts(catalogId = "default", search = null, tag = null, page = null) }
                .isInstanceOf(ValidationException::class.java).hasMessageContaining("Standard texts are off")
            assertThatThrownBy {
                textTools.createText(catalogId = "default", textId = "granted", name = "Granted", alternatives = alternatives, roles = null, placeholders = null, description = null, tags = null)
            }.isInstanceOf(ValidationException::class.java)
        }
    }

    @Test
    fun `a text with a role is created, changed keeping what is left out, and offered by a contract field binding it`() {
        val tenantId = TenantId(createTenant("MCP Texts").id)
        withMediator { SaveFeatureToggle(tenantId.key, KnownFeatures.STANDARD_TEXTS, true).execute() }
        runAsApiKey(tenantId) {
            dataTypeTools.createDataType(
                catalogId = "default",
                dataTypeId = "case",
                name = "Case",
                schema = """{"type":"object","properties":{"applicant":{"type":"string"}}}""",
                description = null,
                tags = null,
                dataExamples = null,
            )
            val created = textTools.createText(
                catalogId = "default",
                textId = "granted",
                name = "Granted",
                alternatives = alternatives,
                roles = roles,
                placeholders = placeholders("applicant"),
                description = "When we agree",
                tags = listOf("decision"),
            )
            assertThat(created.roles.getValue("case").type.ref).isEqualTo("epistola:dataType/case")
            assertThat(created.placeholders.single().expression).isEqualTo("applicant")
            assertThat(created.alternatives.map { it.language }).containsExactly("nl", "en")

            // Only the name is given: the rest is kept.
            val renamed = textTools.updateText(
                catalogId = "default",
                textId = "granted",
                name = "Objection granted",
                description = null,
                tags = null,
                roles = null,
                placeholders = null,
                alternatives = null,
                expectedRevision = created.revision,
            )
            assertThat(renamed.name).isEqualTo("Objection granted")
            assertThat(renamed.description).isEqualTo("When we agree")
            assertThat(renamed.tags).containsExactly("decision")
            assertThat(renamed.roles).isEqualTo(created.roles)
            assertThat(renamed.placeholders).isEqualTo(created.placeholders)
            assertThat(renamed.alternatives).isEqualTo(created.alternatives)
            assertThat(textTools.listTexts(catalogId = "default", search = null, tag = "decision", page = null).map { it.id }).containsExactly("granted")
            assertThat(textTools.getText(catalogId = "default", textId = "granted")?.name).isEqualTo("Objection granted")

            // An expression that cannot be parsed is refused, by the same check as everywhere.
            assertThatThrownBy {
                textTools.updateText(
                    catalogId = "default",
                    textId = "granted",
                    name = null,
                    description = null,
                    tags = null,
                    roles = null,
                    placeholders = placeholders("\$uppercase(salary"),
                    alternatives = null,
                )
            }.isInstanceOf(ValidationException::class.java).hasMessageContaining("placeholder 'applicant' has an unreadable expression")

            templateTools.createTemplate(catalogId = "default", templateId = "letter", name = "Letter", themeId = null, themeCatalogId = null, variantAttributes = null)
            val contract = contractTools.updateDataContract(
                catalogId = "default",
                templateId = "letter",
                dataModel = """{"type":"object","properties":{"case":{"${'$'}ref":"epistola:dataType/case"},"decision":{"${'$'}ref":"https://epistola.app/schemas/richtext-block-v2.json","x-epistola-texts":{"sources":[{"tags":["decision"]}],"roles":{"case":"case"}}}}}""",
                dataExamples = """[{"key":"first","name":"First","data":{"case":{"applicant":"Ann"}}}]""",
            )
            assertThat(contract.dataModel.toString()).contains("x-epistola-texts")
        }
    }
}
