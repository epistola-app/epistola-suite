// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.texts

import app.epistola.catalog.protocol.TextFields
import app.epistola.catalog.schema.DataContracts
import app.epistola.catalog.schema.DataTypeLookup
import app.epistola.catalog.schema.DataTypeScope
import app.epistola.catalog.schema.SchemaReference
import app.epistola.generation.RichTextFields
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.ContentVersion
import app.epistola.suite.catalog.releases.ContentVersions
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.datatypes.DataTypeScopes
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.queries.ResolveFeatureToggles
import app.epistola.suite.generation.PlaceholderFieldsOf
import app.epistola.suite.i18n.TenantLocaleResolver
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.contracts.queries.GetDataContract
import app.epistola.suite.templates.contracts.queries.ResolveDataContract
import app.epistola.suite.templates.queries.variants.GetVariant
import app.epistola.suite.tenants.queries.GetTenant
import app.epistola.suite.texts.queries.ListTexts
import app.epistola.suite.texts.queries.TextOptions
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.jdbi.v3.core.Jdbi
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper

/**
 * What one rich-text field offers at a version already chosen (ADR 0059): shared by the text options
 * a caller asks for, which picks the version as generation would, and by the interactive form, whose
 * request was bound to one at acceptance (contract ADR 0011).
 *
 * A text is offered when the field names it or one of its tags, it has wording in the letter's
 * language, and it has no data type or the contract has a field of its data type that the field can
 * reach (one outside any list, or in the list item the field is in): once for each such field, its
 * placeholders' paths put under that field's.
 */
@Component
class TextOptionsReader(
    private val jdbi: Jdbi,
    private val scopes: DataTypeScopes,
    private val localeResolver: TenantLocaleResolver,
) {
    private val mapper = JsonMapper.builder().build()

    /** Refuses while standard texts, an alpha feature, are off for [tenantKey]. */
    fun requireAvailable(tenantKey: TenantKey) {
        if (ResolveFeatureToggles(tenantKey).query()[KnownFeatures.STANDARD_TEXTS] != true) {
            throw ValidationException("field", "Standard texts are off for this tenant", ValidationCode.STANDARD_TEXTS_UNAVAILABLE)
        }
    }

    /**
     * What [field] (its place in the data, list positions given) of [templateId] offers in
     * [variantKey] at [at] ([release] null for a draft), with each placeholder's value for [data] when
     * given.
     */
    @Suppress("UNCHECKED_CAST")
    fun read(templateId: TemplateId, variantKey: VariantKey, at: CatalogReleaseRef, release: String?, field: String, data: Map<String, Any?>?): TextOptions {
        val fieldPath = TextOffer.inSchema(field)
        val contract = ResolveDataContract(templateId, catalogVersion = at).query()?.contract
        val view = contract?.let { mapper.convertValue(it.fields.node, Map::class.java) as Map<String, Any?> }
        val definition = view?.let { TextFields.at(it, fieldPath) }?.takeIf { it.isRichTextWithFields }
            ?: throw ValidationException("field", "'$field' is not rich text with fields in this template's data contract", ValidationCode.TEXT_FIELD_INVALID)

        val attributes = GetVariant(VariantId(variantKey, templateId), catalogVersion = at).query()?.attributes.orEmpty()
        val tenant = checkNotNull(GetTenant(templateId.tenantKey).query()) { "Tenant ${templateId.tenantKey} not found" }
        val language = localeResolver.resolve(tenant, attributes)
        val culture = localeResolver.resolveCulture(tenant, attributes)

        val fields = PlaceholderFieldsOf.of(contract)
        val placeholders = TextFields.simpleFields(view)
            .filter { TextFields.reaches(fieldPath, it.path) }
            .map { TextOffer.Placeholder(it.path, it.label, data?.let { d -> RichTextFields.valueOf(d, it.path, field, fields, culture) }) }
        val byPath = placeholders.associateBy { it.path }

        val stored = GetDataContract(templateId, catalogVersion = at).query()?.dataModel?.let { mapper.convertValue(it, Map::class.java) as Map<String, Any?> }
        val named = ListTexts(templateId.catalogId, catalogVersion = at).query().filter { TextOffer.names(definition.offer, it.resource) }
        val texts = jdbi.withHandle<List<TextOffer.Text>, Exception> { handle ->
            val scope = scopes.of(handle, ContentVersion(at.catalog, ContentVersions.resolve(handle, at.catalog, at.draft)))
            val typeFields = stored?.let { DataContracts.dataTypeFields(it, scope) }.orEmpty()
                .filter { it.path != fieldPath && TextFields.reaches(fieldPath, it.path) }
            named.flatMap { text ->
                val wording = TextOffer.alternative(text.resource, language) ?: return@flatMap emptyList()
                prefixes(text, scope, typeFields).map { prefix ->
                    TextOffer.Text(text.key.value, text.name, text.description, text.resource.tags, prefix, TextOffer.picked(wording.content, prefix.orEmpty(), byPath))
                }
            }
        }
        return TextOptions(release = release, variantKey = variantKey, language = language, placeholders = placeholders, texts = texts)
    }

    /**
     * Where [text]'s placeholders go: null once for a text without a data type, else the path of each
     * field in [typeFields] of the same data type (the same catalog and key, whatever alias each side
     * uses; ADR 0062). None when the contract has no such field, or the data type cannot be found.
     */
    private fun prefixes(text: Text, scope: DataTypeScope, typeFields: List<app.epistola.catalog.schema.DataTypeField>): List<String?> {
        val reference = text.resource.dataType?.reference ?: return listOf(null)
        val dataType = (reference as? SchemaReference.DataType)?.let { scope.find(it.alias, it.key) } as? DataTypeLookup.Found ?: return emptyList()
        return typeFields.filter { it.dataType == dataType.dataType.identity }.map { it.path }.distinct()
    }
}
