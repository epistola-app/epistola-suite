// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.templates.contracts.commands

import app.epistola.suite.catalog.bindCatalog
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseScoped
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.versionOf
import app.epistola.suite.catalog.requireCatalogEditable
import app.epistola.suite.common.Revisions
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.Command
import app.epistola.suite.mediator.CommandHandler
import app.epistola.suite.security.Permission
import app.epistola.suite.security.RequiresPermission
import app.epistola.suite.templates.TemplateNotFoundException
import app.epistola.suite.templates.TemplateStore
import app.epistola.suite.templates.commands.templateRevision
import app.epistola.suite.templates.contracts.queries.readDataContract
import app.epistola.suite.templates.model.DataContract
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.templates.model.validateDataExampleLimits
import app.epistola.suite.templates.validation.DataModelValidationException
import app.epistola.suite.templates.validation.JsonSchemaValidator
import app.epistola.suite.templates.validation.requireAtLeastOneDataExample
import app.epistola.suite.templates.validation.requireValidDataContractSchema
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode

/**
 * Updates a template's data contract: its schema ([dataModel], or none with [clearDataModel]), its
 * examples and whether its formats are checked ([checkFormats]). What is not given is kept. The examples must satisfy the schema; with [forceUpdate] the
 * update goes through and the failures come back as warnings. An edit makes the variants' ready
 * marks stale, since a variant's readiness covers its contract.
 */
data class UpdateDataContract(
    val templateId: TemplateId,
    val dataModel: ObjectNode? = null,
    val dataExamples: List<DataExample>? = null,
    val clearDataModel: Boolean = false,
    val forceUpdate: Boolean = false,
    /** Whether the contract's formats are checked (contract ADR 0009 part 2); null keeps the template's setting. */
    val checkFormats: Boolean? = null,
    /** The catalog version this addresses; null for its catalog's next version. */
    override val catalogVersion: CatalogReleaseRef?,
    /** The template's revision the change was made against; null to write whatever it is at now. */
    val expectedRevision: Long? = null,
) : CatalogReleaseScoped,
    Command<UpdateDataContractResult>,
    RequiresPermission {
    override val permission = Permission.TEMPLATE_EDIT
    override val tenantKey: TenantKey get() = templateId.tenantKey

    init {
        dataExamples?.let(::validateDataExampleLimits)
    }
}

data class UpdateDataContractResult(
    val contract: DataContract,
    /** Example key -> what the schema says is wrong with it; set only with `forceUpdate`. */
    val warnings: Map<String, List<String>> = emptyMap(),
    /** The template's revision after the write. */
    val revision: Long = 1,
)

@Component
class UpdateDataContractHandler(
    private val jdbi: Jdbi,
    private val objectMapper: ObjectMapper,
    private val jsonSchemaValidator: JsonSchemaValidator,
    private val templates: TemplateStore,
    private val contracts: app.epistola.suite.datatypes.DataContractResolver,
) : CommandHandler<UpdateDataContract, UpdateDataContractResult> {
    override fun handle(command: UpdateDataContract): UpdateDataContractResult {
        val template = command.templateId
        requireCatalogEditable(template.catalogId)
        return jdbi.inTransaction<UpdateDataContractResult, Exception> { handle ->
            val at = handle.versionOf(template.catalogId, command)
            val current = readDataContract(handle, objectMapper, at, template, forUpdate = true)
                ?: throw TemplateNotFoundException(template.tenantKey, template.key)
            // The row is locked now, so its revision holds until this transaction ends.
            Revisions.refuse("Template '${template.key.value}'", command.expectedRevision, templateRevision(handle, at, template))

            val checkFormats = command.checkFormats ?: current.checkFormats
            command.dataModel?.let {
                contracts.requireValid(handle, at, it)
            }
            val dataModel = if (command.clearDataModel) null else command.dataModel ?: current.dataModel
            // The stored contract too when only the setting changes: a default may not match a format checked from now on.
            if (dataModel != null && (command.dataModel != null || checkFormats != current.checkFormats)) {
                jsonSchemaValidator.requireStorableDataModel(contracts.resolve(handle, at, dataModel, checkFormats).orThrow())
            }
            val examples = command.dataExamples ?: current.dataExamples
            requireAtLeastOneDataExample(examples)

            val warnings = mutableMapOf<String, List<String>>()
            if (examples.isNotEmpty()) {
                // Without a contract too: what an example takes from a data type must be there, and stay.
                val contract = dataModel?.let { contracts.resolve(handle, at, it, checkFormats).orThrow() }
                val errors = contracts.resolveExamples(handle, at, examples, saving = true).validate(jsonSchemaValidator, contract)
                if (errors.isNotEmpty()) {
                    if (!command.forceUpdate) throw DataModelValidationException(errors)
                    warnings.putAll(errors.mapValues { (_, list) -> list.map { it.message } })
                }
            }

            val revision = writeContract(handle, templates, objectMapper, at, template, dataModel, examples, checkFormats)

            // As stored: each example by its key, which is its id from now on.
            val stored = TemplateStore.examplesOf(TemplateStore.entriesOf(examples, objectMapper), objectMapper)
            UpdateDataContractResult(DataContract(dataModel, stored, revision, checkFormats), warnings, revision)
        }
    }
}

/**
 * Refuses [model] as a template's data model: not a data contract schema, or a property name the
 * suite cannot address. Judged on the contract as it resolves (ADR 0061 section 2), so a contract
 * that is one data type is an object when the data type is, and the data types' fields are named
 * by the same rule.
 */
internal fun JsonSchemaValidator.requireStorableDataModel(model: app.epistola.suite.templates.validation.ResolvedContract) {
    requireValidDataContractSchema(model.schema)
    val invalidNames = validatePropertyNames(model.fields.node)
    if (invalidNames.isNotEmpty()) error("Invalid property names in schema: ${invalidNames.joinToString()}")
}

/**
 * Saves [template]'s data contract in draft [at]: [dataModel] and [examples], each example by its key (derived
 * when it has none) as the wire form keeps it, and [checkFormats] unless it is null, which keeps the
 * template's setting. The template's revision after the write.
 */
internal fun writeContract(
    handle: org.jdbi.v3.core.Handle,
    templates: TemplateStore,
    objectMapper: ObjectMapper,
    at: ContentVersion,
    template: app.epistola.suite.common.ids.TemplateId,
    dataModel: tools.jackson.databind.node.ObjectNode?,
    examples: List<app.epistola.suite.templates.model.DataExample>,
    checkFormats: Boolean? = null,
): Long = checkNotNull(
    templates.modify(handle, at, template, app.epistola.suite.security.currentUserIdOrNull()?.value, null, "Template '${template.key.value}'") { stored ->
        stored.copy(
            dataModel = dataModel?.let { objectMapper.convertValue(it, object : tools.jackson.core.type.TypeReference<Map<String, Any?>>() {}) },
            dataExamples = TemplateStore.entriesOf(examples, objectMapper),
            checkFormats = checkFormats ?: stored.checkFormats,
        )
    },
) { "Template ${template.key.value} was locked" }.second.revision
