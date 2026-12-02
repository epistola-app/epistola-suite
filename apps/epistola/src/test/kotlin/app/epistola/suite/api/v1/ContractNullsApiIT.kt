// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import app.epistola.suite.EpistolaSuiteApplication
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.security.TenantRole
import app.epistola.suite.testing.AutoConfigureTestHttpClient
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.TestcontainersConfiguration
import app.epistola.suite.testing.UnloggedTablesTestConfiguration
import app.epistola.suite.testing.createApiKey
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
import org.springframework.http.ResponseEntity
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/**
 * A response leaves out an optional property that has no value, and writes `null` only where the
 * contract allows it: the contract types most optional properties without `null`, so
 * `"description": null` broke it (found by fuzzing the 2.1 API against its OpenAPI spec).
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
class ContractNullsApiIT : IntegrationTestBase() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    private val json = JsonMapper.builder().build()

    @Test
    fun `an optional property without a value is left out, not written as null`() {
        val (tenantKey, key) = seedTenantAndKey()
        val draft = withMediator { CatalogApiPaths.version(tenantKey) }

        val created = call(HttpMethod.POST, "$draft/themes", key, """{"key": "plain", "name": "Plain"}""")
        assertThat(created.statusCode).`as`(created.body).isEqualTo(HttpStatus.CREATED)
        val read = call(HttpMethod.GET, "$draft/themes/plain", key)
        assertThat(read.statusCode).`as`(read.body).isEqualTo(HttpStatus.OK)

        for (body in listOf(created.body!!, read.body!!)) {
            val theme = fields(body)
            assertThat(theme).containsEntry("key", "plain")
            assertThat(theme).`as`("no optional property is null: %s", body).doesNotContainValue(null)
            assertThat(theme).doesNotContainKey("description")
        }
    }

    @Test
    fun `a validation error without a machine-readable code leaves the code out`() {
        val (tenantKey, key) = seedTenantAndKey()
        val draft = withMediator { CatalogApiPaths.version(tenantKey) }

        // A required property missing fails in binding, which cannot tell missing from mistyped, so no code.
        val response = call(HttpMethod.POST, "$draft/themes", key, """{"name": "No key"}""")

        assertThat(response.statusCode).`as`(response.body).isEqualTo(HttpStatus.BAD_REQUEST)
        @Suppress("UNCHECKED_CAST")
        val error = (fields(response.body!!)["errors"] as List<Map<String, Any?>>).single()
        assertThat(error).containsEntry("field", "key")
        assertThat(error).`as`(response.body).doesNotContainKey("code")
    }

    @Test
    fun `a required property keeps its null where the contract allows one`() {
        val (tenantKey, key) = seedTenantAndKey()
        val draft = withMediator { CatalogApiPaths.version(tenantKey) }

        // A draft has no release number yet: `version` is required and nullable on CatalogReleaseDto.
        val response = call(HttpMethod.GET, draft, key)

        assertThat(response.statusCode).`as`(response.body).isEqualTo(HttpStatus.OK)
        val release = fields(response.body!!)
        assertThat(release).containsEntry("status", "draft")
        assertThat(release).`as`(response.body).containsKey("version").containsEntry("version", null)
    }

    @Suppress("UNCHECKED_CAST")
    private fun fields(body: String): Map<String, Any?> = json.readValue(body, Map::class.java) as Map<String, Any?>

    private fun call(method: HttpMethod, path: String, apiKey: String, body: String? = null): ResponseEntity<String> = restTemplate.exchange(path, method, HttpEntity(body, headers(apiKey)), String::class.java)

    private fun headers(apiKey: String): HttpHeaders = HttpHeaders().apply {
        contentType = MediaType.parseMediaType("application/vnd.epistola.v2+json")
        accept = listOf(MediaType.parseMediaType("application/vnd.epistola.v2+json"), MediaType.APPLICATION_PROBLEM_JSON)
        set(HttpHeaders.USER_AGENT, "epistola-contract/2.1.1 contract-nulls-it")
        set("X-EP-Node-Id", "test-node-${UUID.randomUUID()}")
        set("Authorization", "ApiKey $apiKey")
    }

    private fun seedTenantAndKey(): Pair<TenantKey, String> = withMediator {
        val tenantKey = TenantKey.of("nul-${UUID.randomUUID().toString().take(8)}")
        createTenant(tenantKey, "Contract Nulls Tenant")
        val created = createApiKey(tenantKey, "contract-nulls-it", roles = TenantRole.entries.toSet())
        tenantKey to created.plaintextKey
    }
}
