// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.migration

import app.epistola.catalog.protocol.CatalogThemeRef
import app.epistola.catalog.protocol.TextAlternative
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.generation.collect.commands.EmitGenerationResult
import app.epistola.suite.generation.collect.domain.ResultStatus
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.default
import app.epistola.suite.texts.commands.CreateText
import app.epistola.suite.themes.commands.CreateTheme
import app.epistola.suite.time.EpistolaClock
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.nio.file.Files
import java.nio.file.Path

/**
 * `docs/upgrades/2.2-rollback-check.sql`, which an operator runs before rolling back to 2.2.x
 * (`docs/upgrades.md`, "Rolling back to 2.2"): it lists what that version ignores, and nothing else.
 * And the way back that page gives after a rollback that came too late.
 */
class RollbackTo22CheckTest : IntegrationTestBase() {
    @Autowired private lateinit var jdbi: Jdbi

    @Autowired private lateinit var mapper: ObjectMapper

    /** One line of the check: what is used, and by which resource of which version. */
    private data class Found(val feature: String, val version: String?, val type: String, val key: String)

    private fun check(tenant: TenantKey): List<Found> = jdbi.withHandle<List<Found>, Exception> { handle ->
        handle.connection.createStatement().use { statement ->
            statement.executeQuery(Files.readString(script())).use { rs ->
                generateSequence { if (rs.next()) rs else null }
                    .map { rs.getString("tenant_key") to Found(rs.getString("feature"), rs.getString("version"), rs.getString("resource_type"), rs.getString("resource_key")) }
                    .toList().filter { it.first == tenant.value }.map { it.second }
            }
        }
    }

    private fun script(): Path = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
        .first { Files.exists(it.resolve("settings.gradle.kts")) }
        .resolve("docs/upgrades/2.2-rollback-check.sql")

    private fun json(text: String): ObjectNode = mapper.readValue(text, ObjectNode::class.java)

    private val address = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string")))

    private val contract by lazy {
        json("""{"${'$'}schema": "https://json-schema.org/draft/2020-12/schema", "type": "object", "properties": {"address": {"${'$'}ref": "epistola:dataType/address"}}}""")
    }

    private val data by lazy { json("""{"address": {"city": "Utrecht"}}""") }

    @Test
    fun `it lists each thing 2_2 ignores, in the draft and in every release holding it`(): Unit = scenario {
        given {
            val tenant = tenant("Rollback check")
            val catalog = CatalogId.default(TenantId(tenant.id))
            val templateId = TemplateId(template(tenant.id, "Letter").id, catalog)
            val variant = VariantId(variant(templateId, "Default").id, templateId)
            execute(CreateTheme(ThemeId(ThemeKey.of("house"), catalog), "House", catalogVersion = null))
            execute(CreateTheme(ThemeId(ThemeKey.of("parks"), catalog), "Parks", inheritsFrom = listOf(CatalogThemeRef("house")), catalogVersion = null))
            execute(CreateDataType(DataTypeId(DataTypeKey.of("address"), catalog), "Address", schema = address, catalogVersion = null))
            execute(UpdateDataContract(templateId, dataModel = contract, dataExamples = listOf(DataExample("e", "E", data)), checkFormats = true, catalogVersion = null))
            released(variant, TestTemplateBuilder.buildMinimal(name = "Letter"))
            Triple(tenant, templateId, variant)
        }.whenever { (tenant, templateId, variant) ->
            execute(
                GenerateDocument(
                    catalog = CatalogId.default(TenantId(tenant.id)),
                    templateId = templateId.key,
                    variantId = variant.key,
                    data = data,
                    filename = "letter.pdf",
                    context = mapOf("caseId" to "42"),
                ),
            )
            tenant to templateId
        }.then { (tenant, templateId), _ ->
            val stored = listOf(
                Triple("data type", "dataType", "address"),
                Triple("format checks", "template", templateId.key.value),
                Triple("includes a data type", "template", templateId.key.value),
                Triple("theme inheritance", "theme", "parks"),
            )
            val versions = check(tenant.id).mapNotNull { it.version }.distinct()
            assertThat(versions).`as`("the release and the draft after it").hasSize(2).contains("next version")
            assertThat(check(tenant.id)).containsExactlyInAnyOrderElementsOf(
                versions.flatMap { version -> stored.map { (feature, type, key) -> Found(feature, version, type, key) } } +
                    Found("caller context", null, "generation request", "1 requests"),
            )
        }
    }

    @Test
    fun `it lists standard texts and the contracts that offer them`(): Unit = scenario {
        given {
            val tenant = tenant("Rollback check texts")
            val catalog = CatalogId.default(TenantId(tenant.id))
            val templateId = TemplateId(template(tenant.id, "Letter").id, catalog)
            execute(SaveFeatureToggle(tenant.id, KnownFeatures.STANDARD_TEXTS, true))
            val wording = mapOf("type" to "doc", "content" to listOf(mapOf("type" to "paragraph", "content" to listOf(mapOf("type" to "text", "text" to "Granted")))))
            execute(CreateText(TextId(TextKey.of("granted"), catalog), "Granted", alternatives = listOf(TextAlternative(mapOf("system.locale" to "en"), wording)), catalogVersion = null))
            val offering = json("""{"type": "object", "properties": {"note": {"${'$'}ref": "https://epistola.app/schemas/richtext-block-v2.json", "x-epistola-texts": {"sources": [{}]}}}}""")
            execute(UpdateDataContract(templateId, dataModel = offering, dataExamples = listOf(DataExample("e", "E", json("{}"))), catalogVersion = null))
            tenant to templateId
        }.whenever { it }.then { (tenant, templateId), _ ->
            assertThat(check(tenant.id)).containsExactlyInAnyOrder(
                Found("standard text", "next version", "text", "granted"),
                Found("offers standard texts", "next version", "template", templateId.key.value),
            )
        }
    }

    @Test
    fun `it lists a result with a context when its request is no longer kept`(): Unit = scenario {
        given {
            val tenant = tenant("Rollback check result")
            val catalog = CatalogId.default(TenantId(tenant.id))
            val templateId = TemplateId(template(tenant.id, "Letter").id, catalog)
            val variant = VariantId(variant(templateId, "Default").id, templateId)
            released(variant, TestTemplateBuilder.buildMinimal(name = "Letter"))
            Triple(tenant, templateId, variant)
        }.whenever { (tenant, templateId, variant) ->
            fun request(context: Map<String, String>?) = execute(
                GenerateDocument(catalog = CatalogId.default(TenantId(tenant.id)), templateId = templateId.key, variantId = variant.key, data = json("{}"), filename = "letter.pdf", context = context),
            )
            for (request in listOf(request(mapOf("caseId" to "42")), request(context = null))) {
                execute(EmitGenerationResult(request, ResultStatus.FAILED, documentId = null, sizeBytes = null, contentType = null, error = "No paper", completedAt = EpistolaClock.offsetDateTime()))
            }
            // Raw SQL because no command does this: requests go with their month's partition.
            jdbi.useHandle<Exception> { it.createUpdate("DELETE FROM document_generation_requests WHERE tenant_key = :t").bind("t", tenant.id).execute() }
            tenant
        }.then { (tenant), _ -> assertThat(check(tenant.id)).containsExactly(Found("caller context", null, "generation result", "1 results")) }
    }

    @Test
    fun `it lists nothing for a tenant that uses none of it`(): Unit = scenario {
        given {
            val tenant = tenant("Rollback check none")
            val catalog = CatalogId.default(TenantId(tenant.id))
            val templateId = TemplateId(template(tenant.id, "Letter").id, catalog)
            execute(CreateTheme(ThemeId(ThemeKey.of("house"), catalog), "House", catalogVersion = null))
            released(VariantId(variant(templateId, "Default").id, templateId), TestTemplateBuilder.buildMinimal(name = "Letter"))
            tenant
        }.whenever { it }.then { tenant, _ -> assertThat(check(tenant.id)).isEmpty() }
    }

    @Test
    fun `a catalog of data types released on 2_2, so without them, is released again with them`(): Unit = scenario {
        given {
            val tenant = tenant("Rollback recovery")
            val catalog = CatalogId.default(TenantId(tenant.id))
            execute(CreateTheme(ThemeId(ThemeKey.of("house"), catalog), "House", catalogVersion = null))
            execute(CreateDataType(DataTypeId(DataTypeKey.of("address"), catalog), "Address", schema = address, catalogVersion = null))
            execute(MarkCatalogReady(catalog, catalogVersion = null))
            execute(ReleaseCatalogDraft(catalog, catalogVersion = null))
            // Raw SQL because no command of this version makes such a release: 2.2 deletes from the one it cuts every type it does not know.
            val deleted = jdbi.withHandle<Int, Exception> { handle ->
                handle.createUpdate(
                    """
                    DELETE FROM release_resources r USING catalog_versions v
                    WHERE v.tenant_key = r.tenant_key AND v.version_id = r.version_id AND v.state = 'released'
                      AND r.tenant_key = :t AND r.resource_type = 'dataType'
                    """,
                ).bind("t", tenant.id).execute()
            }
            assertThat(deleted).isEqualTo(1)
            assertThat(check(tenant.id).map { it.version }).`as`("the draft keeps it").containsExactly("next version")
            catalog
        }.whenever { catalog ->
            execute(MarkCatalogReady(catalog, catalogVersion = null))
            execute(ReleaseCatalogDraft(catalog, catalogVersion = null))
        }.then { catalog, release ->
            assertThat(check(catalog.tenantKey).filter { it.version == release.version }).containsExactly(Found("data type", release.version, "dataType", "address"))
        }
    }
}
