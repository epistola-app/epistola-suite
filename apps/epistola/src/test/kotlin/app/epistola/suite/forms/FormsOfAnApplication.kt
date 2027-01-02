// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.forms

import app.epistola.suite.applications.commands.CreateApplication
import app.epistola.suite.applications.commands.SetApplicationEmbedOrigins
import app.epistola.suite.applications.commands.SetApplicationReturnUrls
import app.epistola.suite.common.ids.ApplicationKey
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.UserKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.documents.commands.GenerateDocument
import app.epistola.suite.documents.interactive.InteractiveGeneration
import app.epistola.suite.documents.interactive.InteractiveTrigger
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.Mediator
import app.epistola.suite.mediator.execute
import app.epistola.suite.security.EpistolaPrincipal
import app.epistola.suite.security.PrincipalApplication
import app.epistola.suite.security.TenantRole
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.contracts.commands.UpdateDataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.TestTemplateBuilder
import app.epistola.suite.testing.default
import app.epistola.suite.testing.publishAndRelease
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.util.UUID

/**
 * An application of its own in [tenant], and a released "Letter" template that requires `name` and
 * `motivation`: what the tests of a form shown in a frame (#1746) ask forms of. Made through commands,
 * inside the test's mediator and principal.
 */
class FormsOfAnApplication(private val mediator: Mediator, private val tenant: TenantKey, returnUrl: String, embedOrigins: List<String>) {
    private val objectMapper = ObjectMapper()
    private val variant = VariantId(VariantKey.INITIAL, TemplateId(TemplateKey.of("letter"), CatalogId.default(TenantId(tenant))))

    val application: ApplicationKey = CreateApplication(tenantKey = tenant, name = "Case system", roles = TenantRole.entries.toSet()).execute().id

    /** The caller: a key of [application]. */
    val caller: EpistolaPrincipal = UserKey.of(UUID.randomUUID()).let { userId ->
        EpistolaPrincipal(
            userId = userId,
            externalId = "apikey:$userId",
            email = "apikey-$userId@npa.epistola",
            displayName = "Case system",
            tenantMemberships = mapOf(tenant to TenantRole.entries.toSet()),
            currentTenantId = tenant,
            application = PrincipalApplication(application, seesAllDocuments = false, ownsUnattributedDocuments = false),
        )
    }

    /** Asks for the letter with a form, sending the name alone; dispatched by [caller]. */
    val request = GenerateDocument(
        catalog = testCatalog(tenant, CatalogKey.DEFAULT),
        templateId = variant.templateId.key,
        variantId = variant.key,
        data = json("""{"name": "Jane"}"""),
        filename = "letter.pdf",
        interactive = InteractiveGeneration(InteractiveTrigger.INCOMPLETE, title = "Letter, case Z-1", returnUrl = returnUrl),
    )

    init {
        SaveFeatureToggle(tenant, KnownFeatures.INTERACTIVE_GENERATION, true).execute()
        SetApplicationReturnUrls(tenant, application, listOf(returnUrl)).execute()
        allow(embedOrigins)
        CreateDocumentTemplate(variant.templateId, "Letter", catalogVersion = null).execute()
        UpdateDataContract(
            templateId = variant.templateId,
            dataModel = json("""{"type": "object", "properties": {"name": {"type": "string"}, "motivation": {"type": "string"}}, "required": ["name", "motivation"]}"""),
            dataExamples = listOf(DataExample("example-1", "Example 1", json("""{"name": "Ada", "motivation": "An example."}"""))),
            catalogVersion = null,
        ).execute()
        UpdateVariantContent(variant, TestTemplateBuilder.buildMinimal(name = "Letter"), catalogVersion = null).execute()
        mediator.publishAndRelease(variant)
        mediator.releaseNext(variant.templateId.catalogId)
    }

    /** Replaces the origins whose pages may show the application's forms. */
    fun allow(embedOrigins: List<String>) {
        SetApplicationEmbedOrigins(tenant, application, embedOrigins).execute()
    }

    private fun json(text: String): ObjectNode = objectMapper.readValue(text, ObjectNode::class.java)
}
