// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.commands

import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.catalogAt
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.catalog.requireCatalogEditable
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.security.currentUserIdOrNull
import app.epistola.suite.templates.DocumentTemplate
import app.epistola.suite.templates.StoredTemplate
import app.epistola.suite.templates.StoredVariant
import app.epistola.suite.templates.TemplateStore
import app.epistola.suite.templates.contracts.commands.requireStorableDataModel
import app.epistola.suite.templates.documentTemplate
import app.epistola.suite.templates.fitsTemplateDescription
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.model.createDefaultTemplateModel
import app.epistola.suite.templates.model.validateDataExampleLimits
import app.epistola.suite.templates.services.TemplateDocumentPreparation
import app.epistola.suite.templates.validation.DataModelValidationException
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.templates.validation.requireAtLeastOneDataExample
import app.epistola.suite.validation.FieldLimits.MAX_NAME_LENGTH
import app.epistola.suite.validation.FieldLimits.MAX_TEMPLATE_DESCRIPTION_LENGTH
import app.epistola.suite.validation.executeOrThrowDuplicate
import app.epistola.suite.validation.validate
import app.epistola.suite.validation.validateResourceKey
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.mapTo
import org.springframework.stereotype.Component
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * Title given to the default variant a new template is created with. Mirrors the title the
 * bundled catalogs give theirs, so a template authored in the UI and one imported from a
 * catalog read the same.
 */
const val DEFAULT_VARIANT_TITLE = "Default"

data class CreateDocumentTemplate(
    val id: TemplateId,
    val name: String,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
    /** Plain-text notes for the template's authors; blank counts as none. */
    val description: String? = null,
    /** The template's data contract; null for none. */
    val dataModel: ObjectNode? = null,
    /**
     * The template's data examples. With either of these the template is created with its contract, held
     * to what [app.epistola.suite.templates.contracts.commands.UpdateDataContract] holds one to: at least
     * one example, each satisfying [dataModel].
     */
    val dataExamples: List<DataExample>? = null,
    /** Whether [dataModel]'s formats are checked (contract ADR 0009 part 2); null leaves it to its dialect. */
    val checkFormats: Boolean? = null,
) : CatalogReleaseScoped,
    Command<DocumentTemplate>,
    RequiresPermission {
    override val permission = Permission.TEMPLATE_EDIT
    override val tenantKey: TenantKey get() = id.tenantKey

    init {
        validateResourceKey("Template", id.key)
        validate("name", name.isNotBlank()) { "Name is required" }
        validate("name", name.length <= MAX_NAME_LENGTH) { "Name must be $MAX_NAME_LENGTH characters or less" }
        validate("description", description.fitsTemplateDescription()) { "Description must be $MAX_TEMPLATE_DESCRIPTION_LENGTH characters or less" }
        dataExamples?.let(::validateDataExampleLimits)
    }
}

@Component
class CreateDocumentTemplateHandler(
    private val jdbi: Jdbi,
    private val templateDocumentPreparation: TemplateDocumentPreparation,
    private val templates: TemplateStore,
    private val jsonSchemaValidator: JsonSchemaValidator,
    private val objectMapper: ObjectMapper,
    private val contracts: app.epistola.suite.datatypes.DataContractResolver,
) : CommandHandler<CreateDocumentTemplate, DocumentTemplate> {
    override fun handle(command: CreateDocumentTemplate): DocumentTemplate {
        requireCatalogEditable(command.id.catalogId)
        val examples = command.dataExamples.orEmpty()
        if (command.dataModel != null || command.dataExamples != null) {
            val resolved = command.dataModel?.let { model ->
                jdbi.withHandle<app.epistola.suite.templates.validation.ResolvedContract, Exception> { handle ->
                    val at = handle.versionOf(command.id.catalogId, command)
                    contracts.requireValid(handle, at, model)
                    contracts.resolve(handle, at, model, command.checkFormats).orThrow()
                }
            }
            resolved?.let { jsonSchemaValidator.requireStorableDataModel(it) }
            requireAtLeastOneDataExample(examples)
            // Without a contract too: what an example takes from a data type must be there, and stay.
            val errors = jdbi.withHandle<Map<String, List<app.epistola.suite.templates.validation.ValidationError>>, Exception> { handle ->
                contracts.resolveExamples(handle, handle.versionOf(command.id.catalogId, command), examples, saving = true).validate(jsonSchemaValidator, resolved)
            }
            if (errors.isNotEmpty()) throw DataModelValidationException(errors)
        }

        val auditUser = currentUserIdOrNull()?.value

        return executeOrThrowDuplicate("template", command.id.key.value) {
            jdbi.inTransaction<DocumentTemplate, Exception> { handle ->
                // The default variant has the fixed VariantKey.INITIAL id — a role-neutral provenance
                // slug, not the mutable is_default role. See its KDoc. Title is required (#631). A
                // variant title discriminates between variants of one template ("Default"/"US
                // English"/"Dutch"), so it is deliberately not the template's name: that is constant
                // across every variant and would distinguish nothing, duplicate the parent in the UI,
                // and go stale on rename. Matches the title the bundled catalogs give their own
                // default variants.
                val variantId = VariantKey.INITIAL
                val prepared = templateDocumentPreparation.prepare(createDefaultTemplateModel(variantId), command.id.catalogKey)
                val template = StoredTemplate(
                    key = command.id.key.value,
                    name = command.name,
                    description = command.description?.takeIf { it.isNotBlank() },
                    dataModel = command.dataModel?.let { objectMapper.convertValue(it, object : TypeReference<Map<String, Any?>>() {}) },
                    dataExamples = TemplateStore.entriesOf(examples, objectMapper),
                    checkFormats = command.checkFormats,
                    variants = listOf(
                        StoredVariant(
                            key = variantId.value,
                            title = DEFAULT_VARIANT_TITLE,
                            isDefault = true,
                            model = templates.storedModel(prepared.templateModelJson),
                        ),
                    ),
                )
                val at = handle.versionOf(command.id.catalogId, command)
                templates.create(handle, at, template, auditUser)
                checkNotNull(documentTemplate(handle, at, command.id)) { "Template ${command.id.key.value} was just written" }
            }
        }
    }
}
