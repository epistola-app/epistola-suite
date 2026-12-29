// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.catalog.protocol.DataTypeExampleEntry
import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.catalog.AuthType
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.DeclareCatalogDependency
import app.epistola.suite.catalog.commands.ExportCatalogZip
import app.epistola.suite.catalog.commands.RegisterCatalog
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.datatypes.queries.GetDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.model.DataExample
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.default
import app.epistola.suite.testing.releaseNext
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.util.LinkedMultiValueMap
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipInputStream

/**
 * A catalog's data type pages (contract ADR 0009): the create dialog makes an object without
 * fields and leads to its page; the page hands the schema editor the schema, the examples by key
 * and its revision; the editor's save keeps an example's key, derives a new one's from its name,
 * and is refused over someone else's save and for what saving a data type refuses; a delete swaps
 * back to the list, and a data type in use is not deleted.
 */
class DataTypeHandlerHtmxTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    private val json = JsonMapper.builder().build()

    private val addressSchema = mapOf(
        "type" to "object",
        "properties" to mapOf("street" to mapOf("type" to "string"), "city" to mapOf("type" to "string")),
        "required" to listOf("city"),
    )
    private val utrecht = DataTypeExampleEntry("utrecht", "Utrecht", mapOf("street" to "Neude 1", "city" to "Utrecht"))

    @Test
    fun `the resources a catalog's source offers say which are data types`(@TempDir dir: Path) {
        val producer = testCatalog(createTenant("Data Type Source").id, CatalogKey.of("shared"))
        val tenant = createTenant("Data Type Browse")
        withMediator {
            CreateCatalog(producer.tenantKey, producer.key, "Shared").execute()
            CreateDataType(DataTypeId(DataTypeKey.of("address"), producer), "Address", schema = addressSchema, catalogVersion = null).execute()
            ZipInputStream(ByteArrayInputStream(ExportCatalogZip(producer, mediator.releaseNext(producer)).execute().zipBytes)).use { zip ->
                generateSequence { zip.nextEntry }.filterNot { it.isDirectory }.forEach { entry ->
                    dir.resolve(entry.name).also { Files.createDirectories(it.parent) }.let { Files.write(it, zip.readAllBytes()) }
                }
            }
            RegisterCatalog(tenantKey = tenant.id, sourceUrl = dir.resolve("catalog.json").toUri().toString(), authType = AuthType.NONE).execute()
        }

        val page = restTemplate.getForEntity("/tenants/${tenant.id.value}/catalogs/shared/browse", String::class.java).body!!

        val slug = page.indexOf("<code>address</code>")
        assertThat(slug).`as`("the data type is listed").isPositive()
        assertThat(page.substring(page.lastIndexOf("<tr", slug), slug)).contains(">data type</span>")
    }

    @Test
    fun `creating a data type makes an object without fields and leads to its page`() {
        val tenant = createTenant("Data Type Create")
        val form = LinkedMultiValueMap<String, String>().apply {
            add("name", "Address")
            add("key", "address")
        }
        val response = restTemplate.postForEntity(
            "/tenants/${tenant.id.value}/catalogs/default/data-types",
            HttpEntity(form, htmxForm()),
            String::class.java,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.headers.getFirst("HX-Location")).contains("/default/data-types/address")
        val created = withMediator { GetDataType(id(tenant.id.value, "address"), catalogVersion = null).query() }!!
        assertThat(created.name).isEqualTo("Address")
        assertThat(created.schema).isEqualTo(mapOf("type" to "object", "properties" to emptyMap<String, Any?>()))
    }

    @Test
    fun `the create dialog refuses a key in use, in the form`() {
        val tenant = createTenant("Data Type Key Taken")
        seed(tenant.id.value)
        val form = LinkedMultiValueMap<String, String>().apply {
            add("name", "Another address")
            add("key", "address")
        }
        val response = restTemplate.postForEntity("/tenants/${tenant.id.value}/catalogs/default/data-types", HttpEntity(form, htmxForm()), String::class.java)

        assertThat(response.statusCode.value()).isEqualTo(422)
        assertThat(response.body).contains("create-data-type-form")
    }

    @Test
    fun `the page lists the data type and hands the schema editor what it edits`() {
        val tenant = createTenant("Data Type Page")
        seed(tenant.id.value)

        val list = restTemplate.getForEntity("/tenants/${tenant.id.value}/catalogs/default/data-types", String::class.java).body!!
        assertThat(list).contains("data-type-row").contains("/data-types/address")

        val page = restTemplate.getForEntity("/tenants/${tenant.id.value}/catalogs/default/data-types/address", String::class.java).body!!
        assertThat(page).contains("epistola:dataType/address")
        assertThat(page).contains("data-type-schema-editor").contains("data-readonly=\"false\"").contains("data-revision=\"1\"")
        val schema = json.readTree(page.substringAfter("id=\"data-type-schema\" type=\"application/json\">").substringBefore("</script>"))
        assertThat(schema.at("/properties/city/type").asString()).isEqualTo("string")
        val examples = json.readTree(page.substringAfter("id=\"data-type-examples\" type=\"application/json\">").substringBefore("</script>"))
        assertThat(examples.single().get("id").asString()).isEqualTo("utrecht")
        assertThat(examples.single().at("/data/city").asString()).isEqualTo("Utrecht")
        // The data types its references resolve in: its own catalog's, itself among them.
        val reach = json.readTree(page.substringAfter("id=\"data-type-reach\" type=\"application/json\">").substringBefore("</script>"))
        assertThat(reach.get("catalogs").get(reach.get("root").asString()).get("dataTypes").toList().map { it.get("key").asString() }).containsExactly("address")
    }

    @Test
    fun `the list shows the data types of the catalogs it declares, linked where they are changed`() {
        val tenant = createTenant("Data Type Others")
        val shared = CatalogKey.of("shared")
        withMediator {
            CreateCatalog(tenant.id, shared, "Shared").execute()
            CreateDataType(DataTypeId(DataTypeKey.of("postcode"), testCatalog(tenant.id, shared)), "Postcode", schema = mapOf("type" to "string"), catalogVersion = null).execute()
        }
        val before = restTemplate.getForEntity("/tenants/${tenant.id.value}/catalogs/default/data-types", String::class.java).body!!
        assertThat(before).doesNotContain("Postcode")

        withMediator { DeclareCatalogDependency(CatalogId.default(TenantId(tenant.id)), testCatalog(tenant.id, shared), catalogVersion = null).execute() }

        val list = restTemplate.getForEntity("/tenants/${tenant.id.value}/catalogs/default/data-types", String::class.java).body!!
        assertThat(list).contains("Postcode").contains("/catalogs/${testCatalog(tenant.id, shared).address}/data-types/postcode")
    }

    @Test
    fun `saving keeps an example's key and derives a new one's from its name`() {
        val tenant = createTenant("Data Type Save")
        seed(tenant.id.value)

        val response = save(
            tenant.id.value,
            """
            {"schema": {"type":"object","properties":{"street":{"type":"string"},"city":{"type":"string"},"postcode":{"type":"string"}},"required":["city"]},
             "dataExamples": [
               {"id":"utrecht","name":"Utrecht centre","data":{"city":"Utrecht"}},
               {"id":"3f1c-new","name":"Den Haag","data":{"city":"Den Haag","postcode":"2511 AA"}}
             ],
             "expectedRevision": 1}
            """,
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        val body = json.readTree(response.body)
        assertThat(body.get("revision").asLong()).isEqualTo(2)
        assertThat(body.get("dataExamples").toList().map { it.get("id").asString() }).containsExactly("utrecht", "den-haag")
        val stored = withMediator { GetDataType(id(tenant.id.value, "address"), catalogVersion = null).query() }!!
        assertThat((stored.schema["properties"] as Map<*, *>).keys).contains("postcode")
        assertThat(stored.dataExamples.map { it.key to it.name }).containsExactly("utrecht" to "Utrecht centre", "den-haag" to "Den Haag")
    }

    @Test
    fun `saving over someone else's save is refused, and so is an example the schema refuses`() {
        val tenant = createTenant("Data Type Save Refused")
        seed(tenant.id.value)

        val stale = save(tenant.id.value, """{"dataExamples": [], "expectedRevision": 7}""")
        assertThat(stale.statusCode).isEqualTo(HttpStatus.PRECONDITION_FAILED)

        val invalid = save(tenant.id.value, """{"dataExamples": [{"id":"bare","name":"Bare","data":{"street":"Neude 1"}}], "expectedRevision": 1}""")
        assertThat(invalid.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(json.readTree(invalid.body).get("detail").asString()).isNotBlank()
        assertThat(withMediator { GetDataType(id(tenant.id.value, "address"), catalogVersion = null).query() }!!.dataExamples).containsExactly(utrecht)
    }

    @Test
    fun `a save the page cannot have sent is refused as a bad request, not failed`() {
        val tenant = createTenant("datatype-page-malformed").id
        seed(tenant.value)

        assertThat(save(tenant.value, """{"schema": {"type": """).statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(save(tenant.value, """{"dataExamples": [{"name": "x"}]}""").statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `deleting swaps back to the list, and a data type in use stays`() {
        val tenant = createTenant("Data Type Delete")
        seed(tenant.id.value)
        withMediator {
            CreateDataType(DataTypeId(DataTypeKey.of("unused"), CatalogId.default(TenantId(tenant.id))), "Unused", schema = mapOf("type" to "string"), catalogVersion = null).execute()
            CreateDocumentTemplate(
                id = TemplateId(TemplateKey.of("letter"), CatalogId.default(TenantId(tenant.id))),
                name = "Letter",
                catalogVersion = null,
                dataModel = json.readTree("""{"type":"object","properties":{"to":{"${'$'}ref":"epistola:dataType/address"}}}""") as tools.jackson.databind.node.ObjectNode,
                dataExamples = listOf(DataExample(id = "one", name = "One", data = json.readTree("""{"to":{"city":"Utrecht"}}""") as tools.jackson.databind.node.ObjectNode)),
            ).execute()
        }

        val deleted = postHtmx("/tenants/${tenant.id.value}/catalogs/default/data-types/unused/delete")
        assertThat(deleted.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(deleted.headers.getFirst("HX-Push-Url")).endsWith("/data-types")
        assertThat(withMediator { GetDataType(id(tenant.id.value, "unused"), catalogVersion = null).query() }).isNull()

        val refused = postHtmx("/tenants/${tenant.id.value}/catalogs/default/data-types/address/delete")
        assertThat(refused.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(json.readTree(refused.body).get("error").asString()).contains("letter")
        assertThat(withMediator { GetDataType(id(tenant.id.value, "address"), catalogVersion = null).query() }).isNotNull()
    }

    private fun id(tenantKey: String, key: String) = DataTypeId(DataTypeKey.of(key), CatalogId.default(TenantId(app.epistola.suite.common.ids.TenantKey.of(tenantKey))))

    private fun seed(tenantKey: String) = withMediator {
        CreateDataType(id(tenantKey, "address"), "Address", schema = addressSchema, dataExamples = listOf(utrecht), catalogVersion = null).execute()
    }

    private fun save(tenantKey: String, body: String): ResponseEntity<String> = restTemplate.exchange(
        "/tenants/$tenantKey/catalogs/default/data-types/address/schema",
        HttpMethod.PATCH,
        HttpEntity(body, HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }),
        String::class.java,
    )

    private fun postHtmx(url: String): ResponseEntity<String> = restTemplate.postForEntity(url, HttpEntity<Void>(HttpHeaders().apply { set("HX-Request", "true") }), String::class.java)

    private fun htmxForm() = HttpHeaders().apply {
        contentType = MediaType.APPLICATION_FORM_URLENCODED
        set("HX-Request", "true")
    }
}
