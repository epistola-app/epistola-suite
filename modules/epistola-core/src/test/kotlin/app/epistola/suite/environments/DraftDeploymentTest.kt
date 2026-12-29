// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.environments

import app.epistola.suite.catalog.commands.ContinueEverydayWork
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CreateCatalogDraft
import app.epistola.suite.catalog.releases.DeleteCatalogDraft
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.catalog.releases.GetCatalogDraft
import app.epistola.suite.catalog.system.SYSTEM_CATALOG_KEY
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.EnvironmentId
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.documents.batch.DocumentGenerationExecutor
import app.epistola.suite.documents.commands.BatchGenerationItem
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.documents.commands.GenerateDocumentBatch
import app.epistola.suite.documents.model.DocumentGenerationRequest
import app.epistola.suite.documents.model.RequestStatus
import app.epistola.suite.documents.preview.PreviewDataHandling
import app.epistola.suite.documents.queries.AnalyzeTemplateData
import app.epistola.suite.documents.queries.GetDocument
import app.epistola.suite.documents.queries.GetGenerationJob
import app.epistola.suite.documents.queries.ListGenerationJobs
import app.epistola.suite.documents.queries.PreviewDocument
import app.epistola.suite.environments.commands.CreateEnvironment
import app.epistola.suite.environments.commands.DeployCatalogRelease
import app.epistola.suite.environments.commands.UndeployCatalogRelease
import app.epistola.suite.environments.commands.UpdateEnvironment
import app.epistola.suite.environments.queries.GetEnvironmentLatest
import app.epistola.suite.environments.queries.ListDeploymentHistory
import app.epistola.suite.environments.queries.ListDeployments
import app.epistola.suite.fonts.FontByteCache
import app.epistola.suite.fonts.queries.ResolveFontFace
import app.epistola.suite.generation.GenerationService
import app.epistola.suite.generation.release.CatalogSelection
import app.epistola.suite.generation.release.ReleaseRenderSource
import app.epistola.suite.i18n.TenantLocaleResolver
import app.epistola.suite.mediator.DispatchOutcome
import app.epistola.suite.mediator.Query
import app.epistola.suite.mediator.QueryListener
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.storage.DocumentContentStore
import app.epistola.suite.templates.commands.UpdateDocumentTemplate
import app.epistola.suite.templates.commands.variants.CreateVariant
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.nextVersion
import app.epistola.suite.testing.publishAndRelease
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.themes.commands.CreateTheme
import io.micrometer.core.instrument.MeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Import
import org.springframework.transaction.support.TransactionSynchronizationManager
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * An environment's override: what it uses as its latest version of a catalog. A release it serves
 * (a rollback), or a draft, rendered live — never a draft on production. A request naming an exact
 * release is not affected; a range is.
 */
@Import(FontLookupProbe::class)
class DraftDeploymentTest : IntegrationTestBase() {

    @Autowired private lateinit var fontLookups: FontLookupProbe

    private val objectMapper = ObjectMapper()

    @Autowired private lateinit var jdbi: Jdbi

    @Autowired private lateinit var contentStore: DocumentContentStore

    @Autowired private lateinit var meterRegistry: MeterRegistry

    @Autowired private lateinit var generationService: GenerationService

    @Autowired private lateinit var schemaValidator: JsonSchemaValidator

    @Autowired private lateinit var localeResolver: TenantLocaleResolver

    @Autowired private lateinit var releaseRenderSource: ReleaseRenderSource

    @Autowired private lateinit var draftRenderer: app.epistola.suite.generation.DraftDocumentRenderer

    // Integration tests wire a fake executor that never renders, so run the production one.
    private val realExecutor by lazy {
        DocumentGenerationExecutor(
            jdbi, generationService, mediator, objectMapper, schemaValidator, contentStore,
            meterRegistry, localeResolver, releaseRenderSource, draftRenderer,
            retentionDays = 7, maxDocumentSizeMb = 50,
        )
    }

    private val default = CatalogKey.DEFAULT
    private val test = EnvironmentKey.of("test")
    private val production = EnvironmentKey.of("production")

    private data class Setup(val tenant: TenantKey, val variant: VariantId)

    private fun contract(required: String): ObjectNode = objectMapper.readValue(
        """{"type": "object", "properties": {"$required": {"type": "string"}}, "required": ["$required"]}""",
        ObjectNode::class.java,
    )

    private fun data(field: String) = objectMapper.createObjectNode().put(field, "x")

    /** A letter released as 1.0.0 and 1.0.1 (both requiring `name`), served by `test` and `production`. */
    private fun setup(name: String): Setup = withMediator {
        val tenant = createTenant(name).id
        val templateId = TemplateId(app.epistola.suite.templates.commands.CreateDocumentTemplate(TemplateId(app.epistola.suite.common.ids.TemplateKey.of("letter"), testCatalog(TenantId(tenant), default)), "Letter", catalogVersion = null).execute().id, testCatalog(TenantId(tenant), default))
        val variant = VariantId(app.epistola.suite.common.ids.VariantKey.of("standard"), templateId)
        CreateVariant(id = variant, title = "Standard", description = null, attributes = emptyMap(), catalogVersion = null).execute()
        UpdateDataContract(templateId, dataModel = contract("name"), dataExamples = listOf(DataExample("e", "E", data("name"))), catalogVersion = null).execute()
        app.epistola.suite.templates.commands.variants.UpdateVariantContent(variant, TestTemplateBuilder.buildMinimal(name = "Letter"), catalogVersion = null).execute()
        mediator.publishAndRelease(variant)
        app.epistola.suite.templates.commands.variants.UpdateVariantContent(variant, TestTemplateBuilder.buildMinimal(name = "Letter 2"), catalogVersion = null).execute()
        mediator.publishAndRelease(variant)
        for (key in listOf(test, production)) {
            CreateEnvironment(EnvironmentId(key, TenantId(tenant)), key.value, production = key == production).execute()
            DeployCatalogRelease(EnvironmentId(key, TenantId(tenant)), testCatalog(EnvironmentId(key, TenantId(tenant)).tenantKey, default), "1.0.0").execute()
            DeployCatalogRelease(EnvironmentId(key, TenantId(tenant)), testCatalog(EnvironmentId(key, TenantId(tenant)).tenantKey, default), "1.0.1").execute()
        }
        Setup(tenant, variant)
    }

    private fun env(setup: Setup, key: EnvironmentKey) = EnvironmentId(key, TenantId(setup.tenant))

    private fun nextVersion(setup: Setup): String = withMediator { GetCatalogDraft(testCatalog(setup.tenant, default)).query()!!.versionId }

    /** Deploys draft [draftId] (the next version by default) to [environment]. */
    private fun deployDraft(setup: Setup, environment: EnvironmentKey, draftId: String = nextVersion(setup)) = withMediator { DeployCatalogRelease(env(setup, environment), testCatalog(env(setup, environment).tenantKey, default), draftId).execute() }

    private fun generate(setup: Setup, environment: EnvironmentKey?, selector: String? = null, field: String = "name"): DocumentGenerationRequest = withMediator {
        GenerateDocument(
            catalog = testCatalog(setup.tenant, CatalogKey.DEFAULT),
            templateId = setup.variant.templateId.key,
            variantId = setup.variant.key,
            environmentId = environment,
            releaseVersion = selector,
            data = data(field),
            filename = null,
        ).execute()
    }

    @Test
    fun `a request naming no version gets the highest release served, and rolling back is undeploying the newer one`() {
        val setup = setup("deploy-rollback")
        assertThat(generate(setup, production).releaseVersion).`as`("the highest it serves").isEqualTo("1.0.1")
        assertThat(generate(setup, production, "1.0.0").releaseVersion).`as`("an exact release").isEqualTo("1.0.0")

        withMediator { UndeployCatalogRelease(env(setup, production), testCatalog(env(setup, production).tenantKey, default), "1.0.1").execute() }

        assertThat(generate(setup, production).releaseVersion).isEqualTo("1.0.0")
        assertThat(generate(setup, production, "^1.0.0").releaseVersion).isEqualTo("1.0.0")
        assertThat(generate(setup, test).releaseVersion).`as`("other environments are unaffected").isEqualTo("1.0.1")
    }

    @Test
    fun `a draft is deployed by its id, at most one per catalog, and another replaces it in the history`() {
        val setup = setup("deploy-draft-replace")
        val work = withMediator { CreateCatalogDraft(testCatalog(setup.tenant, default), name = "Redesign").execute() }
        deployDraft(setup, test)

        val replaced = deployDraft(setup, test, work.versionId)

        assertThat(replaced.isDraft).isTrue()
        assertThat(replaced.draftName).isEqualTo("Redesign")
        assertThat(withMediator { ListDeployments(setup.tenant, testCatalog(setup.tenant, default), test).query() }.map { it.version ?: it.draftName })
            .`as`("the draft first, then the releases").containsExactly("Redesign", "1.0.1", "1.0.0")
        assertThat(withMediator { ListDeploymentHistory(env(setup, test)).query() }.take(3).map { Triple(it.action, it.version, it.draftLabel) }).containsExactly(
            Triple(DeploymentAction.DEPLOYED, null, "Redesign"),
            Triple(DeploymentAction.UNDEPLOYED, null, "Next release"),
            Triple(DeploymentAction.DEPLOYED, null, "Next release"),
        )
        assertThat(withMediator { UndeployCatalogRelease(env(setup, test), testCatalog(env(setup, test).tenantKey, default), work.versionId).execute() }).isTrue()
        assertThat(generate(setup, test).releaseVersion).isEqualTo("1.0.1")
    }

    @Test
    fun `a deployed draft renders live for a request naming no version, and its documents say so`() {
        val setup = setup("override-draft")
        deployDraft(setup, test)
        // The draft now asks for another field than every release: only a render of the draft wants it.
        withMediator { UpdateDataContract(setup.variant.templateId, dataModel = contract("reference"), dataExamples = listOf(DataExample("e", "E", data("reference"))), forceUpdate = true, catalogVersion = null).execute() }

        val accepted = generate(setup, test, field = "reference")
        assertThat(accepted.releaseVersion).isNull()
        assertThat(accepted.draftLabel).isEqualTo("Next release")
        assertThat(generate(setup, test, "^1.0.0").releaseVersion).`as`("a range matches releases only").isEqualTo("1.0.1")
        assertThat(generate(setup, test, "1.0.1").releaseVersion).`as`("so does a number").isEqualTo("1.0.1")

        withMediator { realExecutor.execute(accepted) }
        val job = withMediator { GetGenerationJob(setup.tenant, accepted.id).query()!! }
        assertThat(job.request.status).`as`(job.request.errorMessage ?: "").isEqualTo(RequestStatus.COMPLETED)
        val document = withMediator { GetDocument(setup.tenant, job.items.single().documentKey!!).query()!! }
        assertThat(document.releaseVersion).isNull()
        assertThat(document.draftId).isEqualTo(accepted.draftId)
        assertThat(document.draftLabel).isEqualTo("Next release")

        // Data the release wants but the draft does not: the draft is what is validated.
        val stale = generate(setup, test, field = "name")
        withMediator { realExecutor.execute(stale) }
        assertThat(withMediator { GetGenerationJob(setup.tenant, stale.id).query()!! }.request.errorMessage).contains("reference")

        val preview = withMediator {
            PreviewDocument(testCatalog(setup.tenant, default), setup.variant.templateId.key, data("reference"), variantId = setup.variant.key, environmentId = test, catalogVersion = null).query()
        }
        assertThat(String(preview, 0, 5)).`as`("previewing through the environment renders the draft").isEqualTo("%PDF-")
    }

    @Test
    fun `a preview through an environment marks missing data, in its draft and in its release, and generation still fails`() {
        val setup = setup("override-marked")
        val nothing = objectMapper.createObjectNode()
        fun preview(handling: PreviewDataHandling) = withMediator {
            PreviewDocument(testCatalog(setup.tenant, default), setup.variant.templateId.key, nothing, variantId = setup.variant.key, environmentId = test, dataHandling = handling, catalogVersion = null).query()
        }

        for (serves in listOf("a release", "a draft")) {
            if (serves == "a draft") deployDraft(setup, test)
            assertThat(String(preview(PreviewDataHandling(markMissing = true)), 0, 5)).`as`(serves).isEqualTo("%PDF-")
            // Named rather than missing data, which marking used data alone does not excuse.
            if (serves == "a draft") assertThatThrownBy { preview(PreviewDataHandling(markUsed = true)) }.`as`(serves).hasMessageContaining("name")

            val accepted = withMediator {
                GenerateDocument(catalog = testCatalog(setup.tenant, default), templateId = setup.variant.templateId.key, variantId = setup.variant.key, environmentId = test, data = nothing, filename = null).execute()
            }
            withMediator { realExecutor.execute(accepted) }
            val request = withMediator { GetGenerationJob(setup.tenant, accepted.id).query()!! }.request
            assertThat(request.status).`as`(serves).isEqualTo(RequestStatus.FAILED)
            assertThat(request.errorMessage).`as`(serves).contains("name")
        }
    }

    @Test
    fun `a batch through an environment serving a draft renders the draft`() {
        val setup = setup("override-batch")
        deployDraft(setup, test)

        val batch = withMediator {
            GenerateDocumentBatch(
                setup.tenant,
                listOf(BatchGenerationItem(templateId = setup.variant.templateId.key, variantId = setup.variant.key, data = data("name"), filename = null, environmentId = test, catalog = setup.variant.templateId.catalogId)),
            ).execute()
        }

        val request = withMediator { ListGenerationJobs(setup.tenant).query() }.single { it.batchId == batch }
        assertThat(request.draftLabel).isEqualTo("Next release")
        assertThat(request.releaseVersion).isNull()
    }

    @Test
    fun `production serves only releases`() {
        val setup = setup("override-production")
        assertThatThrownBy { deployDraft(setup, production) }
            .isInstanceOf(EnvironmentDeploymentRefusedException::class.java)
            .hasMessageContaining("production")

        deployDraft(setup, test)
        assertThatThrownBy { withMediator { UpdateEnvironment(env(setup, test), "test", production = true).execute() } }
            .`as`("marking it production while it serves a draft")
            .isInstanceOf(EnvironmentDeploymentRefusedException::class.java)
            .hasMessageContaining("Next release")
    }

    @Test
    fun `discarding a deployed draft undeploys it, recorded in the history`() {
        val setup = setup("override-discard")
        val work = withMediator { CreateCatalogDraft(testCatalog(setup.tenant, default), name = "Redesign").execute() }
        deployDraft(setup, test, work.versionId)
        assertThat(generate(setup, test).draftLabel).isEqualTo("Redesign")

        withMediator { DeleteCatalogDraft(testCatalog(setup.tenant, default), DraftRef.Id(work.versionId)).execute() }

        assertThat(withMediator { ListDeployments(setup.tenant, testCatalog(setup.tenant, default), test).query() }.none { it.isDraft }).isTrue()
        assertThat(generate(setup, test).releaseVersion).isEqualTo("1.0.1")
        assertThat(withMediator { ListDeploymentHistory(env(setup, test)).query() }.take(2).map { Triple(it.action, it.version, it.draftLabel) }).containsExactly(
            Triple(DeploymentAction.UNDEPLOYED, null, "Redesign"),
            Triple(DeploymentAction.DEPLOYED, null, "Redesign"),
        )
    }

    @Test
    fun `a deployment names a draft by its id, so another draft taking over the next version does not move it`() {
        val setup = setup("override-promote")
        val next = deployDraft(setup, test)
        val work = withMediator { CreateCatalogDraft(testCatalog(setup.tenant, default), name = "Redesign").execute() }

        withMediator {
            val at = CatalogReleaseRef(testCatalog(setup.tenant, default), DraftRef.Id(work.versionId))
            MarkCatalogReady(testCatalog(setup.tenant, default), catalogVersion = at).execute()
            ReleaseCatalogDraft(testCatalog(setup.tenant, default), catalogVersion = at, continueEverydayWork = ContinueEverydayWork(keepPreviousAs = "Old next")).execute()
        }

        val deployed = withMediator { ListDeployments(setup.tenant, testCatalog(setup.tenant, default), test).query() }.single { it.isDraft }
        assertThat(deployed.versionId).isEqualTo(next.versionId)
        assertThat(deployed.draftName).isEqualTo("Old next")
    }

    @Test
    fun `what each environment uses for no version is the draft it serves, else its highest release`() {
        val setup = setup("override-latest")
        deployDraft(setup, test)

        assertThat(withMediator { GetEnvironmentLatest(setup.tenant, production).query().mapKeys { it.key.key } })
            .isEqualTo(mapOf(default to CatalogSelection.Release("1.0.1")))
        assertThat((withMediator { GetEnvironmentLatest(setup.tenant, test).query().mapKeys { it.key.key } }.getValue(default) as CatalogSelection.Draft).source.label)
            .isEqualTo("Next release")

        withMediator { UndeployCatalogRelease(env(setup, test), testCatalog(env(setup, test).tenantKey, default), nextVersion(setup)).execute() }
        assertThat(withMediator { GetEnvironmentLatest(setup.tenant, test).query().mapKeys { it.key.key } })
            .isEqualTo(mapOf(default to CatalogSelection.Release("1.0.1")))
    }

    @Test
    fun `analysing data through an environment serving a draft checks the draft's contract`() {
        val setup = setup("override-analyze")
        deployDraft(setup, test)
        withMediator { UpdateDataContract(setup.variant.templateId, dataModel = contract("reference"), dataExamples = listOf(DataExample("e", "E", data("reference"))), forceUpdate = true, catalogVersion = null).execute() }
        fun analyze(environment: EnvironmentKey) = withMediator {
            AnalyzeTemplateData(testCatalog(setup.tenant, default), setup.variant.templateId.key, data("name"), variantId = setup.variant.key, environmentId = environment).query()
        }

        assertThat(analyze(production).valid).`as`("production's release asks for name").isTrue()
        assertThat(analyze(test).valid).`as`("test's draft asks for reference").isFalse()
    }

    @Test
    fun `releasing a deployed draft keeps the deployment, as the release that keeps its id, logged as released`() {
        val setup = setup("deploy-released")
        val work = withMediator { CreateCatalogDraft(testCatalog(setup.tenant, default), name = "Redesign").execute() }
        val ref = CatalogReleaseRef(testCatalog(setup.tenant, default), DraftRef.Id(work.versionId))
        withMediator {
            app.epistola.suite.templates.commands.variants.UpdateVariantContent(setup.variant, TestTemplateBuilder.buildMinimal(name = "Letter 3"), catalogVersion = ref).execute()
            MarkCatalogReady(testCatalog(setup.tenant, default), catalogVersion = ref).execute()
        }
        deployDraft(setup, test, work.versionId)

        val released = withMediator { ReleaseCatalogDraft(testCatalog(setup.tenant, default), catalogVersion = ref).execute() }

        val deployed = withMediator { ListDeployments(setup.tenant, testCatalog(setup.tenant, default), test).query() }.first()
        assertThat(deployed.isDraft).isFalse()
        assertThat(deployed.version).isEqualTo(released.version)
        assertThat(deployed.versionId).`as`("the release keeps the draft's id").isEqualTo(work.versionId)
        assertThat(withMediator { ListDeploymentHistory(env(setup, test)).query() }.first().let { Triple(it.action, it.version, it.draftLabel) })
            .isEqualTo(Triple(DeploymentAction.RELEASED, released.version, "Redesign"))
        assertThat(generate(setup, test).releaseVersion).isEqualTo(released.version)
    }

    @Test
    fun `a document from a draft is rendered outside any transaction, each font read on its own`() {
        val setup = setup("override-draft-tx")
        withMediator {
            val theme = ThemeId(ThemeKey.of("house"), testCatalog(TenantId(setup.tenant), default))
            CreateTheme(theme, "House", documentStyles = mapOf("fontFamily" to mapOf("key" to "inter", "catalogKey" to SYSTEM_CATALOG_KEY.value)), catalogVersion = null).execute()
            UpdateDocumentTemplate(setup.variant.templateId, themeId = theme.key, themeCatalog = testCatalog(setup.variant.templateId.tenantKey, default), catalogVersion = null).execute()
        }
        // Using the system font pinned the system release, whose font the draft reads from that
        // release. Undeclared, the system catalog is read live, through the font query this watches.
        // Only the 1.x upgrade leaves a used catalog undeclared (CatalogBorrowing.undeclared); no command does.
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate(
                "DELETE FROM catalog_version_dependencies WHERE tenant_key = :t AND catalog_id = (SELECT catalog_id FROM catalogs WHERE tenant_key = :t AND catalog_key = 'default')",
            ).bind("t", setup.tenant).execute()
        }
        deployDraft(setup, test)
        val accepted = generate(setup, test)
        fontLookups.inTransaction.clear()

        withMediator { realExecutor.execute(accepted) }

        assertThat(withMediator { GetGenerationJob(setup.tenant, accepted.id).query()!! }.request.status).isEqualTo(RequestStatus.COMPLETED)
        assertThat(fontLookups.inTransaction).`as`("the theme's font was read while rendering").isNotEmpty()
        assertThat(fontLookups.inTransaction).`as`("no read during the render ran inside a transaction held for it").containsOnly(false)
    }
}

/** Records, for each font face lookup, whether a transaction was still open when it finished. */
@TestConfiguration
class FontLookupProbe : QueryListener {
    val inTransaction: MutableList<Boolean> = java.util.Collections.synchronizedList(mutableListOf())

    override fun onQuery(query: Query<*>, outcome: DispatchOutcome, error: Throwable?) {
        if (query is ResolveFontFace) inTransaction += TransactionSynchronizationManager.isActualTransactionActive()
    }
}
