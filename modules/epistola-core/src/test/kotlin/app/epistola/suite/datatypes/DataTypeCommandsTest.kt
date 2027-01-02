// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeclareCatalogDependency
import app.epistola.suite.catalog.commands.ExportCatalogZip
import app.epistola.suite.catalog.commands.ImportCatalogZip
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.releases.ReleaseChannel
import app.epistola.suite.catalog.releases.ReleaseProvenance
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.commands.DeleteDataType
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.datatypes.queries.GetDataType
import app.epistola.suite.datatypes.queries.ListDataTypes
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Data types as a catalog resource (contract ADR 0009, suite ADR 0061): stored, checked on save, indexed, exported. */
class DataTypeCommandsTest : IntegrationTestBase() {
    private val letters = CatalogKey.of("letters")
    private val shared = CatalogKey.of("shared")

    private val addressSchema = mapOf(
        "type" to "object",
        "properties" to mapOf("street" to mapOf("type" to "string"), "city" to mapOf("type" to "string")),
        "required" to listOf("street", "city"),
    )
    private val utrecht = DataTypeExampleEntry("utrecht", "Utrecht", mapOf("street" to "Neude 1", "city" to "Utrecht"))

    private fun tenant(name: String): TenantKey {
        val tenant = createTenant(name).id
        withMediator { listOf(letters, shared).forEach { CreateCatalog(tenant, it, it.value).execute() } }
        return tenant
    }

    private fun id(tenant: TenantKey, key: String, catalog: CatalogKey = letters) = DataTypeId(DataTypeKey.of(key), testCatalog(tenant, catalog))

    private fun create(tenant: TenantKey, key: String, schema: Map<String, Any?>, examples: List<DataTypeExampleEntry> = emptyList(), catalog: CatalogKey = letters) = withMediator {
        CreateDataType(id(tenant, key, catalog), key.replaceFirstChar { it.uppercase() }, schema = schema, dataExamples = examples, catalogVersion = null).execute()
    }

    private fun refused(block: () -> Unit): ValidationException = assertThrows<ValidationException> { block() }

    @Test
    fun `a data type is created, read, listed, changed on its revision and deleted`() {
        val tenant = tenant("datatype-lifecycle")
        val created = create(tenant, "address", addressSchema, listOf(utrecht))
        assertThat(created.schema).isEqualTo(addressSchema)
        assertThat(created.dataExamples).containsExactly(utrecht)

        withMediator {
            val changed = UpdateDataType(id(tenant, "address"), "Postal address", description = "Where letters go", schema = addressSchema, dataExamples = listOf(utrecht), catalogVersion = null, expectedRevision = created.revision).execute()
            assertThat(changed!!.name).isEqualTo("Postal address")
            assertThat(GetDataType(id(tenant, "address"), catalogVersion = null).query()!!.description).isEqualTo("Where letters go")
            assertThat(ListDataTypes(testCatalog(tenant, letters), catalogVersion = null).query().map { it.key.value }).containsExactly("address")
            assertThrows<Exception>("an edit made on a revision since moved on") {
                UpdateDataType(id(tenant, "address"), "Stale", schema = addressSchema, catalogVersion = null, expectedRevision = created.revision).execute()
            }

            assertThat(DeleteDataType(id(tenant, "address"), catalogVersion = null).execute()).isTrue()
            assertThat(GetDataType(id(tenant, "address"), catalogVersion = null).query()).isNull()
        }
    }

    @Test
    fun `an update changes the members it names and keeps the others`() {
        val tenant = tenant("datatype-partial")
        create(tenant, "address", addressSchema, listOf(utrecht))
        val amsterdam = DataTypeExampleEntry("amsterdam", "Amsterdam", mapOf("street" to "Dam 1", "city" to "Amsterdam"))
        val withCountry = addressSchema + ("properties" to (addressSchema.getValue("properties") as Map<*, *>) + ("country" to mapOf("type" to "string")))
        val address = id(tenant, "address")

        /** The name, description, tags, schema and examples stored after [change]. */
        fun after(change: UpdateDataType): List<Any?> = withMediator {
            change.execute()
            GetDataType(address, catalogVersion = null).query()!!.let { listOf(it.name, it.description, it.resource.tags.orEmpty(), it.schema, it.dataExamples) }
        }

        assertThat(after(UpdateDataType(address, name = "Postal address", catalogVersion = null))).isEqualTo(listOf("Postal address", null, emptyList<String>(), addressSchema, listOf(utrecht)))
        assertThat(after(UpdateDataType(address, description = "Where letters go", tags = listOf("party"), catalogVersion = null)))
            .isEqualTo(listOf("Postal address", "Where letters go", listOf("party"), addressSchema, listOf(utrecht)))
        assertThat(after(UpdateDataType(address, schema = withCountry, catalogVersion = null)))
            .isEqualTo(listOf("Postal address", "Where letters go", listOf("party"), withCountry, listOf(utrecht)))
        assertThat(after(UpdateDataType(address, dataExamples = listOf(utrecht, amsterdam), catalogVersion = null)))
            .isEqualTo(listOf("Postal address", "Where letters go", listOf("party"), withCountry, listOf(utrecht, amsterdam)))
        // Empty is a value of its own: it removes what was there.
        assertThat(after(UpdateDataType(address, description = "", tags = emptyList(), dataExamples = emptyList(), catalogVersion = null)))
            .isEqualTo(listOf("Postal address", null, emptyList<String>(), withCountry, emptyList<DataTypeExampleEntry>()))
    }

    @Test
    fun `two updates at once to different members both stay`() {
        val tenant = tenant("datatype-overlap")
        create(tenant, "address", addressSchema)
        val address = id(tenant, "address")

        whileHeldOpen(
            hold = { UpdateDataType(address, tags = listOf("party"), catalogVersion = null).execute() },
            contend = { withMediator { UpdateDataType(address, name = "Postal address", catalogVersion = null).execute() } },
        )

        val stored = withMediator { GetDataType(address, catalogVersion = null).query()!! }
        assertThat(stored.name).isEqualTo("Postal address")
        assertThat(stored.resource.tags).containsExactly("party")
    }

    @Test
    fun `saving refuses what the contract refuses, at the place it is`() {
        val tenant = tenant("datatype-refusals")

        val external = refused { create(tenant, "web", mapOf("type" to "object", "properties" to mapOf("a" to mapOf("\$ref" to "https://example.com/a.json")))) }
        assertThat(external.code).isEqualTo(ValidationCode.SCHEMA_REFERENCE_EXTERNAL)
        assertThat(external.field).isEqualTo("schema#/properties/a/\$ref")

        assertThat(refused { create(tenant, "named", mapOf("\$id" to "https://example.com/named", "type" to "object")) }.code).isEqualTo(ValidationCode.DATA_TYPE_ID_PRESENT)
        assertThat(refused { create(tenant, "reserved", mapOf("type" to "object", "properties" to mapOf("\$epistolaExample" to mapOf("type" to "string")))) }.code).isEqualTo(ValidationCode.SCHEMA_PROPERTY_RESERVED)
        // A default is filled into examples once resolved: a reference-shaped one would read as a reference.
        val referenceDefault = mapOf("type" to "object", "default" to mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht"))
        assertThat(refused { create(tenant, "defaulted", referenceDefault) }.code).isEqualTo(ValidationCode.SCHEMA_PROPERTY_RESERVED)

        val wrong = refused { create(tenant, "address", addressSchema, listOf(DataTypeExampleEntry("bare", "Bare", mapOf("street" to "Neude 1")))) }
        assertThat(wrong.code).isEqualTo(ValidationCode.DATA_TYPE_EXAMPLE_INVALID)
        assertThat(wrong.field).isEqualTo("dataExamples[0].data")
        assertThat(refused { create(tenant, "address", addressSchema, listOf(utrecht, utrecht.copy(name = "Again"))) }.code).isEqualTo(ValidationCode.DATA_TYPE_EXAMPLE_KEY_DUPLICATE)

        // A data type is JSON Schema 2020-12, its formats checked (contract ADR 0009 part 2).
        val draft7 = refused { create(tenant, "older", mapOf("\$schema" to "http://json-schema.org/draft-07/schema#", "type" to "object")) }
        assertThat(draft7.code).isEqualTo(ValidationCode.SCHEMA_DIALECT_UNSUPPORTED)
        assertThat(draft7.field).isEqualTo("schema#/\$schema")
        val contact = mapOf("type" to "object", "properties" to mapOf("email" to mapOf("type" to "string", "format" to "email")))
        val badEmail = refused { create(tenant, "contact", contact, listOf(DataTypeExampleEntry("broken", "Broken", mapOf("email" to "not an address")))) }
        assertThat(badEmail.code).isEqualTo(ValidationCode.DATA_TYPE_EXAMPLE_INVALID)

        // A cycle is judged with the data type as it will be: b includes a, so a may not include b.
        create(tenant, "loop-a", mapOf("type" to "object"))
        create(tenant, "loop-b", mapOf("type" to "object", "properties" to mapOf("a" to mapOf("\$ref" to "epistola:dataType/loop-a"))))
        val cycle = refused {
            withMediator { UpdateDataType(id(tenant, "loop-a"), "Loop a", schema = mapOf("type" to "object", "properties" to mapOf("b" to mapOf("\$ref" to "epistola:dataType/loop-b"))), catalogVersion = null).execute() }
        }
        assertThat(cycle.code).isEqualTo(ValidationCode.DATA_TYPE_CYCLE)
    }

    @Test
    fun `an example may take a value from its own or another data type's example, resolved before it is judged`() {
        val tenant = tenant("datatype-examples")
        create(tenant, "address", addressSchema, listOf(utrecht, DataTypeExampleEntry("again", "Again", mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht"))))
        val party = mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/address")))
        create(tenant, "party", party, listOf(DataTypeExampleEntry("someone", "Someone", mapOf("address" to mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht")))))

        val missing = refused { create(tenant, "client", party, listOf(DataTypeExampleEntry("nobody", "Nobody", mapOf("address" to mapOf("\$epistolaExample" to "epistola:dataType/address#nowhere"))))) }
        assertThat(missing.code).isEqualTo(ValidationCode.DATA_EXAMPLE_MISSING)
    }

    @Test
    fun `a reference to a data type nothing here has, or through an undeclared alias, is refused when it is new`() {
        val tenant = tenant("datatype-references")
        val unresolved = refused { create(tenant, "party", mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/address")))) }
        assertThat(unresolved.code).isEqualTo(ValidationCode.CATALOG_REFERENCE_UNRESOLVED)

        create(tenant, "address", addressSchema, catalog = shared)
        val undeclared = refused { create(tenant, "party", mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/shared/address")))) }
        assertThat(undeclared.code).isEqualTo(ValidationCode.CATALOG_NOT_DECLARED)
    }

    @Test
    fun `a data type another one includes is not deleted`() {
        val tenant = tenant("datatype-in-use")
        create(tenant, "address", addressSchema)
        create(tenant, "party", mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/address"))))

        val refusal = assertThrows<DataTypeInUseException> { withMediator { DeleteDataType(id(tenant, "address"), catalogVersion = null).execute() } }
        assertThat(refusal.message).contains("dataType party")
        withMediator { assertThat(DeleteDataType(id(tenant, "party"), catalogVersion = null).execute()).isTrue() }
        withMediator { assertThat(DeleteDataType(id(tenant, "address"), catalogVersion = null).execute()).isTrue() }
    }

    @Test
    fun `an example taking a value from a declared catalog's data type is judged through that data type`() {
        val tenant = tenant("datatype-across")
        create(tenant, "address", addressSchema, listOf(utrecht), catalog = shared)
        withMediator { DeclareCatalogDependency(testCatalog(tenant, letters), testCatalog(tenant, shared), catalogVersion = null).execute() }

        val needsPostcode = mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/shared/address", "required" to listOf("postalCode"))))
        val example = DataTypeExampleEntry("someone", "Someone", mapOf("address" to mapOf("\$epistolaExample" to "epistola:dataType/shared/address#utrecht")))
        assertThat(refused { create(tenant, "party", needsPostcode, listOf(example)) }.code).isEqualTo(ValidationCode.DATA_TYPE_EXAMPLE_INVALID)

        val party = create(tenant, "party", mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/shared/address"))), listOf(example))
        assertThat(party.dataExamples).containsExactly(example)
    }

    @Test
    fun `a released data type is exported and installed elsewhere as it was`() {
        val a = tenant("datatype-export")
        val b = createTenant("datatype-install").id
        val again = DataTypeExampleEntry("again", "Again", mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht"))
        create(a, "address", addressSchema, listOf(utrecht, again), catalog = shared)
        val zip = withMediator {
            UpdateDataType(id(a, "address", shared), "Address", tags = listOf("party"), schema = addressSchema, dataExamples = listOf(utrecht, again), catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(a, shared), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(a, shared), version = "1.0.0", catalogVersion = null).execute()
            ExportCatalogZip(testCatalog(a, shared), "1.0.0").execute().zipBytes
        }

        withMediator {
            ImportCatalogZip(tenantKey = b, zipBytes = zip, provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute()
            val installed = GetDataType(id(b, "address", shared), catalogVersion = null).query()!!
            assertThat(installed.resource).isEqualTo(GetDataType(id(a, "address", shared), catalogVersion = null).query()!!.resource)
            assertThat(installed.resource.tags).containsExactly("party")
            assertThat(installed.dataExamples).containsExactly(utrecht, again)
        }
    }

    @Test
    fun `a catalog including another catalog's data type installs where that catalog is`() {
        val a = tenant("datatype-dependent-export")
        val b = createTenant("datatype-dependent-install").id
        create(a, "address", addressSchema, catalog = shared)
        val zips = withMediator {
            MarkCatalogReady(testCatalog(a, shared), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(a, shared), version = "1.0.0", catalogVersion = null).execute()
            DeclareCatalogDependency(testCatalog(a, letters), testCatalog(a, shared), catalogVersion = null).execute()
            CreateDataType(id(a, "party"), "Party", schema = mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/shared/address"))), catalogVersion = null).execute()
            MarkCatalogReady(testCatalog(a, letters), catalogVersion = null).execute()
            ReleaseCatalogDraft(catalog = testCatalog(a, letters), version = "1.0.0", catalogVersion = null).execute()
            listOf(shared, letters).map { ExportCatalogZip(testCatalog(a, it), "1.0.0").execute().zipBytes }
        }

        withMediator {
            zips.forEach { ImportCatalogZip(tenantKey = b, zipBytes = it, provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute() }
            assertThat(GetDataType(id(b, "party"), catalogVersion = null).query()).isNotNull
        }
    }

    @Test
    fun `an example another example takes its value from is not removed`() {
        val tenant = tenant("datatype-example-in-use")
        val delft = DataTypeExampleEntry("delft", "Delft", mapOf("street" to "Markt 1", "city" to "Delft"))
        fun update(examples: List<DataTypeExampleEntry>) = withMediator { UpdateDataType(id(tenant, "address"), "Address", schema = addressSchema, dataExamples = examples, catalogVersion = null).execute() }
        create(tenant, "address", addressSchema, listOf(utrecht, delft))
        val party = mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/address")))
        create(tenant, "party", party, listOf(DataTypeExampleEntry("someone", "Someone", mapOf("address" to mapOf("\$epistolaExample" to "epistola:dataType/address#utrecht")))))

        val removed = refused { update(listOf(delft)) }
        assertThat(removed.code).isEqualTo(ValidationCode.DATA_EXAMPLE_MISSING)
        assertThat(removed.field).isEqualTo("dataExamples")
        assertThat(removed.message).contains("'utrecht'").contains("data type 'party'")
        assertThat(refused { update(listOf(utrecht.copy(key = "utrecht-city"), delft)) }.message).`as`("renamed: gone under the key it is taken by").contains("'utrecht'")

        assertThat(update(listOf(utrecht))!!.dataExamples).`as`("one nothing takes").containsExactly(utrecht)
    }

    @Test
    fun `a reference through the own catalog's key is refused, as in a contract`() {
        val tenant = tenant("datatype-own-key")
        create(tenant, "address", addressSchema)

        val refused = refused { create(tenant, "party", mapOf("type" to "object", "properties" to mapOf("address" to mapOf("\$ref" to "epistola:dataType/letters/address")))) }

        assertThat(refused.code).isEqualTo(ValidationCode.DEPENDENCY_CATALOG_UNDECLARED)
        assertThat(refused.field).isEqualTo("schema#/properties/address/\$ref")

        val example = DataTypeExampleEntry("someone", "Someone", mapOf("address" to mapOf("\$epistolaExample" to "epistola:dataType/letters/address#utrecht")))
        assertThat(refused { create(tenant, "client", mapOf("type" to "object"), listOf(example)) }.field).isEqualTo("dataExamples[0].data#/address")
    }
}
