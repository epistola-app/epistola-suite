// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.datatypes.commands.UpdateDataType
import app.epistola.suite.mediator.execute
import app.epistola.suite.testing.AutoConfigureTestHttpClient
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.TestcontainersConfiguration
import app.epistola.suite.testing.UnloggedTablesTestConfiguration
import app.epistola.suite.testing.createApiKey
import app.epistola.suite.testing.default
import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import java.util.UUID

/**
 * The REST data type operations, `getTemplateDataContract` and a template's `checkFormats` (contract
 * ADR 0009) over HTTP: what each answers, with which headers and status.
 */
@Import(
    TestcontainersConfiguration::class,
    UnloggedTablesTestConfiguration::class,
    CollectSmokeSecurityConfig::class,
)
@SpringBootTest(
    classes = [EpistolaSuiteApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "epistola.demo.enabled=false",
        "epistola.generation.polling.enabled=false",
    ],
)
@AutoConfigureTestHttpClient
@ActiveProfiles("test")
class EpistolaDataTypeApiIT : IntegrationTestBase() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    private val address = """{"type":"object","properties":{"street":{"type":"string"},"city":{"type":"string"}},"required":["city"]}"""

    @Test
    fun `a data type is created, read on its revision, changed, marked ready, listed and deleted`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        val types = "${draft(tenantKey)}/data-types"

        val created = send(HttpMethod.POST, types, apiKey, """{"key":"address","name":"Address","description":"Where letters go","tags":["party"],"schema":$address,"dataExamples":[{"key":"utrecht","name":"Utrecht","data":{"city":"Utrecht"}}]}""")
        assertThat(created.statusCode).describedAs(created.body).isEqualTo(HttpStatus.CREATED)
        assertThat(created.headers.location.toString()).endsWith("/data-types/address")
        assertThat(JsonPath.read<String>(created.body!!, "$.status")).isEqualTo("new")
        assertThat(JsonPath.read<List<String>>(created.body!!, "$.tags")).containsExactly("party")

        val read = send(HttpMethod.GET, "$types/address", apiKey)
        assertThat(read.statusCode).isEqualTo(HttpStatus.OK)
        val etag = requireNotNull(read.headers.eTag)
        assertThat(JsonPath.read<String>(read.body!!, "$.schema.properties.city.type")).isEqualTo("string")
        assertThat(JsonPath.read<String>(read.body!!, "$.dataExamples[0].data.city")).isEqualTo("Utrecht")

        // Only the name is sent: everything else is kept.
        val renamed = send(HttpMethod.PATCH, "$types/address", apiKey, """{"name":"Postal address"}""", ifMatch = etag)
        assertThat(renamed.statusCode).describedAs(renamed.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(renamed.body!!, "$.description")).isEqualTo("Where letters go")
        assertThat(JsonPath.read<List<String>>(renamed.body!!, "$.dataExamples[*].key")).containsExactly("utrecht")
        assertThat(renamed.headers.eTag).isNotEqualTo(etag)

        val stale = send(HttpMethod.PATCH, "$types/address", apiKey, """{"name":"Stale"}""", ifMatch = etag)
        assertThat(stale.statusCode).isEqualTo(HttpStatus.PRECONDITION_FAILED)

        // An empty description removes it, null would keep it.
        val cleared = send(HttpMethod.PATCH, "$types/address", apiKey, """{"description":""}""")
        assertThat(cleared.statusCode).describedAs(cleared.body).isEqualTo(HttpStatus.OK)
        assertThat(readOptional<Any?>(cleared.body!!, "$.description")).isNull()

        val ready = send(HttpMethod.POST, "$types/address/mark-ready", apiKey)
        assertThat(ready.statusCode).describedAs(ready.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<String>(ready.body!!, "$.status")).isEqualTo("ready")

        val listed = send(HttpMethod.GET, "$types?tag=party&size=10", apiKey)
        assertThat(JsonPath.read<List<String>>(listed.body!!, "$.items[*].key")).containsExactly("address")
        assertThat(JsonPath.read<Int>(listed.body!!, "$.page.total")).isEqualTo(1)
        assertThat(JsonPath.read<List<String>>(send(HttpMethod.GET, "$types?q=nothing", apiKey).body!!, "$.items")).isEmpty()

        assertThat(send(HttpMethod.DELETE, "$types/address", apiKey).statusCode).isEqualTo(HttpStatus.NO_CONTENT)
        val gone = send(HttpMethod.GET, "$types/address", apiKey)
        assertThat(gone.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(JsonPath.read<String>(gone.body!!, "$.dataTypeKey")).isEqualTo("address")
    }

    @Test
    fun `a change without If-Match keeps what another change stored while it waited`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        val types = "${draft(tenantKey)}/data-types"
        assertThat(send(HttpMethod.POST, types, apiKey, """{"key":"address","name":"Address","schema":$address}""").statusCode).isEqualTo(HttpStatus.CREATED)
        val stricter = mapOf("type" to "object", "properties" to mapOf("city" to mapOf("type" to "string", "minLength" to 1)))
        val id = DataTypeId(DataTypeKey.of("address"), CatalogId.default(TenantId(tenantKey)))

        val renamed = whileHeldOpen(
            hold = { UpdateDataType(id, "Address", schema = stricter, catalogVersion = null).execute() },
            contend = { send(HttpMethod.PATCH, "$types/address", apiKey, """{"name":"Postal address"}""") },
        )

        assertThat(renamed.statusCode).describedAs(renamed.body).isEqualTo(HttpStatus.OK)
        val stored = send(HttpMethod.GET, "$types/address", apiKey).body!!
        assertThat(JsonPath.read<String>(stored, "$.name")).isEqualTo("Postal address")
        assertThat(JsonPath.read<Map<String, Any?>>(stored, "$.schema")).`as`("the schema stored while the rename waited").isEqualTo(stricter)
    }

    @Test
    fun `a template's contract is read bundled as application schema json, its checkFormats kept, and the data type it uses is listed and kept`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        val version = draft(tenantKey)
        assertThat(send(HttpMethod.POST, "$version/data-types", apiKey, """{"key":"address","name":"Address","schema":$address}""").statusCode).isEqualTo(HttpStatus.CREATED)

        val template = send(
            HttpMethod.POST,
            "$version/templates",
            apiKey,
            """{"key":"letter","name":"Letter","checkFormats":false,
               "dataModel":{"type":"object","properties":{"to":{"${'$'}ref":"epistola:dataType/address","required":["street"]}}},
               "dataExamples":[{"key":"first","name":"First","data":{"to":{"street":"Neude 1","city":"Utrecht"}}}]}""",
        )
        assertThat(template.statusCode).describedAs(template.body).isEqualTo(HttpStatus.CREATED)
        assertThat(JsonPath.read<Boolean>(template.body!!, "$.checkFormats")).isFalse()
        // The stored contract, its reference kept, as an editor writes it back.
        assertThat(JsonPath.read<String>(template.body!!, "$.dataModel.properties.to['${'$'}ref']")).isEqualTo("epistola:dataType/address")

        val updated = send(HttpMethod.PATCH, "$version/templates/letter", apiKey, """{"checkFormats":true}""")
        assertThat(updated.statusCode).describedAs(updated.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<Boolean>(updated.body!!, "$.checkFormats")).isTrue()
        // Omitted keeps it.
        val renamed = send(HttpMethod.PATCH, "$version/templates/letter", apiKey, """{"name":"Letter to a customer"}""")
        assertThat(JsonPath.read<Boolean>(renamed.body!!, "$.checkFormats")).isTrue()

        val bundled = send(HttpMethod.GET, "$version/templates/letter/data-contract", apiKey, accept = "application/schema+json")
        assertThat(bundled.statusCode).describedAs(bundled.body).isEqualTo(HttpStatus.OK)
        assertThat(bundled.headers.contentType!!.isCompatibleWith(MediaType.parseMediaType("application/schema+json"))).describedAs("${bundled.headers.contentType}").isTrue()
        assertThat(JsonPath.read<String>(bundled.body!!, "$.properties.to['${'$'}ref']")).isEqualTo("#/${'$'}defs/address")
        assertThat(JsonPath.read<List<String>>(bundled.body!!, "$.properties.to.required")).containsExactly("street")
        assertThat(JsonPath.read<String>(bundled.body!!, "$['${'$'}defs'].address.properties.city.type")).isEqualTo("string")

        val usage = send(HttpMethod.GET, "$version/data-types/address/usage", apiKey)
        assertThat(usage.statusCode).describedAs(usage.body).isEqualTo(HttpStatus.OK)
        assertThat(JsonPath.read<List<String>>(usage.body!!, "$.items[*].resourceKey")).containsExactly("letter")
        assertThat(JsonPath.read<List<Boolean>>(usage.body!!, "$.items[*].narrowed")).containsExactly(true)

        val inUse = send(HttpMethod.DELETE, "$version/data-types/address", apiKey)
        assertThat(inUse.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(JsonPath.read<String>(inUse.body!!, "$.type")).isEqualTo("https://epistola.app/errors/conflict")
        assertThat(JsonPath.read<String>(inUse.body!!, "$.dataTypeKey")).isEqualTo("address")

        assertThat(send(HttpMethod.GET, "$version/templates/missing/data-contract", apiKey, accept = "application/schema+json").statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `a refused data type says why in a registered validation code`() {
        val (tenantKey, apiKey) = seedTenantAndKey()
        val types = "${draft(tenantKey)}/data-types"

        val external = send(HttpMethod.POST, types, apiKey, """{"key":"party","name":"Party","schema":{"${'$'}ref":"https://example.com/party.json"}}""")
        assertThat(external.statusCode).describedAs(external.body).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(JsonPath.read<List<String>>(external.body!!, "$.errors[*].code")).containsExactly("catalog-schema-reference-external")

        // A data type that would include itself through another.
        assertThat(send(HttpMethod.POST, types, apiKey, """{"key":"address","name":"Address","schema":{"type":"object"}}""").statusCode).isEqualTo(HttpStatus.CREATED)
        assertThat(send(HttpMethod.POST, types, apiKey, """{"key":"party","name":"Party","schema":{"type":"object","properties":{"home":{"${'$'}ref":"epistola:dataType/address"}}}}""").statusCode).isEqualTo(HttpStatus.CREATED)
        val cycle = send(HttpMethod.PATCH, "$types/address", apiKey, """{"schema":{"type":"object","properties":{"owner":{"${'$'}ref":"epistola:dataType/party"}}}}""")
        assertThat(cycle.statusCode).describedAs(cycle.body).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(JsonPath.read<List<String>>(cycle.body!!, "$.errors[*].code")).containsExactly("catalog-data-type-cycle")

        // A missing data type is the draft's reference guard's to report, as for every reference.
        val dangling = send(HttpMethod.POST, types, apiKey, """{"key":"letter-to","name":"Letter to","schema":{"${'$'}ref":"epistola:dataType/missing"}}""")
        assertThat(dangling.statusCode).describedAs(dangling.body).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(JsonPath.read<List<String>>(dangling.body!!, "$.errors[*].code")).containsExactly("catalog-reference-unresolved")
    }

    private fun send(method: HttpMethod, path: String, apiKey: String, body: String? = null, ifMatch: String? = null, accept: String? = null) = restTemplate.exchange(
        path,
        method,
        HttpEntity(
            body,
            baseHeaders(apiKey).apply {
                ifMatch?.let { set(HttpHeaders.IF_MATCH, it) }
                accept?.let { setAccept(listOf(MediaType.parseMediaType(it), MediaType.APPLICATION_PROBLEM_JSON)) }
            },
        ),
        String::class.java,
    )

    private fun draft(tenantKey: TenantKey): String = withMediator { CatalogApiPaths.version(tenantKey) }

    private fun baseHeaders(apiKey: String): HttpHeaders = HttpHeaders().apply {
        contentType = MediaType.parseMediaType("application/vnd.epistola.v2+json")
        accept = listOf(MediaType.parseMediaType("application/vnd.epistola.v2+json"))
        set(HttpHeaders.USER_AGENT, "epistola-contract/2.2.0 data-type-it")
        set("X-EP-Node-Id", "test-node-${UUID.randomUUID()}")
        set("Authorization", "ApiKey $apiKey")
    }

    private fun seedTenantAndKey(): Pair<TenantKey, String> = withMediator {
        val tenantKey = TenantKey.of("dt-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenantKey, "Data Type API Tenant")
        tenantKey to createApiKey(tenantKey, "dt-it").plaintextKey
    }
}
