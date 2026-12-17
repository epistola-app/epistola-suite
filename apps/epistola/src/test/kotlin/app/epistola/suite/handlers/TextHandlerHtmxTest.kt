// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.common.ids.TextId
import app.epistola.suite.common.ids.TextKey
import app.epistola.suite.datatypes.commands.CreateDataType
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.default
import app.epistola.suite.testing.withoutSystemCatalog
import app.epistola.suite.texts.queries.GetText
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.util.LinkedMultiValueMap
import tools.jackson.databind.json.JsonMapper

/**
 * A catalog's standard text pages (ADR 0059, alpha, behind the standard-texts feature): gone while the
 * feature is off; the create dialog makes a text with one empty wording and leads to its page; the
 * page hands the editor the wording per language, the revision, and the data types it may name with
 * their fields; saving stores settings, data type and wording together, refusing a save over someone
 * else's and wording a text may not hold.
 */
class TextHandlerHtmxTest : BaseIntegrationTest() {
    @Autowired
    private lateinit var restTemplate: TestHttpClient

    private val json = JsonMapper.builder().build()

    private fun tenant(name: String, on: Boolean = true): TenantKey {
        val tenant = createTenant(name).id
        if (on) withMediator { SaveFeatureToggle(tenant, KnownFeatures.STANDARD_TEXTS, enabled = true).execute() }
        return tenant
    }

    private fun withCase(tenant: TenantKey) = withMediator {
        CreateDataType(
            DataTypeId(DataTypeKey.of("case"), CatalogId.default(TenantId(tenant))),
            "Case",
            schema = mapOf("type" to "object", "properties" to mapOf("applicant" to mapOf("type" to "string", "title" to "Applicant"))),
            catalogVersion = null,
        ).execute()
    }

    private fun create(tenant: TenantKey): ResponseEntity<String> = restTemplate.postForEntity(
        "/tenants/${tenant.value}/catalogs/default/texts",
        HttpEntity(
            LinkedMultiValueMap<String, String>().apply {
                add("name", "Objection granted")
                add("key", "granted")
                add("language", "nl")
            },
            HttpHeaders().apply {
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                set("HX-Request", "true")
            },
        ),
        String::class.java,
    )

    private fun save(tenant: TenantKey, body: String): ResponseEntity<String> = restTemplate.exchange(
        "/tenants/${tenant.value}/catalogs/default/texts/granted",
        HttpMethod.PATCH,
        HttpEntity(body, HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }),
        String::class.java,
    )

    private fun stored(tenant: TenantKey) = withMediator { GetText(TextId(TextKey.of("granted"), CatalogId.default(TenantId(tenant))), catalogVersion = null).query() }

    private fun script(page: String, id: String) = json.readTree(page.substringAfter("id=\"$id\" type=\"application/json\">").substringBefore("</script>"))

    @Test
    fun `the pages are gone while the feature is off`() {
        val tenant = tenant("Texts off", on = false)

        assertThat(restTemplate.getForEntity("/tenants/${tenant.value}/catalogs/default/texts", String::class.java).statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(create(tenant).statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `creating a text leads to its page, which hands the editor its wording, revision and data types`() {
        val tenant = tenant("Texts create")
        withCase(tenant)

        val created = create(tenant)
        assertThat(created.headers.getFirst("HX-Location")).contains("/default/texts/granted")
        assertThat(stored(tenant)!!.alternatives.map { it.language }).containsExactly("nl")

        val list = restTemplate.getForEntity("/tenants/${tenant.value}/catalogs/default/texts", String::class.java).body!!
        assertThat(list).contains("text-row").contains("/texts/granted")
        val page = restTemplate.getForEntity("/tenants/${tenant.value}/catalogs/default/texts/granted", String::class.java).body!!
        assertThat(page).contains("data-text-editor").contains("data-readonly=\"false\"").contains("data-revision=\"1\"")
            .contains("value=\"epistola:dataType/case\"").doesNotContain("text-no-data-types")
            // Where the editor and what can be put in the text go; a boosted form would load the page again on save.
            .contains("data-text-content").contains("data-text-panel").contains("hx-boost=\"false\"")
            .contains("id=\"text-settings\"").contains("popover=\"auto\"")
            // Renamed and moved like every resource, from its page.
            .contains("resource-rename").contains("resource-move")
        // The languages offered to add: the tenant's own document language first.
        val languages = script(page, "text-languages").let { tags -> (0 until tags.size()).map { tags[it].asString() } }
        assertThat(languages).startsWith("en").contains("nl").doesNotHaveDuplicates()
        val alternatives = script(page, "text-alternatives")
        assertThat(alternatives[0].get("language").asString()).isEqualTo("nl")
        assertThat(alternatives[0].get("content").get("type").asString()).isEqualTo("doc")
        val fields = script(page, "text-placeholders").get("epistola:dataType/case")
        assertThat(fields.size()).isEqualTo(1)
        assertThat(fields[0].get("path").asString()).isEqualTo("applicant")
        assertThat(fields[0].get("label").asString()).isEqualTo("Applicant")
        assertThat(fields[0].get("type").asString()).isEqualTo("string")
    }

    @Test
    fun `the create dialog offers the language as a choice, the tenant's own first`() {
        val tenant = tenant("Texts dialog")

        val dialog = restTemplate.exchange(
            "/tenants/${tenant.value}/catalogs/default/texts/new",
            HttpMethod.GET,
            HttpEntity<Void>(HttpHeaders().apply { set("HX-Request", "true") }),
            String::class.java,
        ).body!!

        val options = Regex("""<option value="([^"]+)"( selected="selected")?>([^<]+)</option>""").findAll(dialog.substringAfter("<select id=\"language\"").substringBefore("</select>")).toList()
        assertThat(options.first().groupValues[1]).describedAs("the installation's document language is en-US").isEqualTo("en")
        assertThat(options.first().groupValues[2]).isNotEmpty()
        assertThat(options.first().groupValues[3]).isEqualTo("English (en)")
        assertThat(options.map { it.groupValues[1] }).contains("nl").doesNotHaveDuplicates().allMatch { !it.contains('-') }
    }

    @Test
    fun `the list names each text's tags, languages and data type`() {
        val tenant = tenant("Texts list")
        withCase(tenant)
        create(tenant)
        save(tenant, """{"name": "Granted", "tags": ["decision"], "dataType": "epistola:dataType/case", "alternatives": [{"language": "nl", "content": {"type": "doc", "content": [{"type": "paragraph"}]}}], "expectedRevision": 1}""")

        val list = restTemplate.getForEntity("/tenants/${tenant.value}/catalogs/default/texts", String::class.java).body!!
        val row = list.substringAfter("data-testid=\"text-row\"").substringBefore("</tr>")

        // Renamed and moved like every resource, from its row.
        assertThat(row).contains("resource-row-refactor").contains("resource=text:")
        assertThat(row).contains(">Granted<").contains(">granted<").contains(">decision<").contains(">nl<")
            // By its name, not its reference.
            .contains(">Case<").doesNotContain(">epistola:dataType/case<")
    }

    @Test
    fun `a catalog without data types says where to add one`() {
        val tenant = tenant("Texts no types")
        // The system catalog every catalog starts with declared may have data types of its own.
        withMediator { withoutSystemCatalog(CatalogId.default(TenantId(tenant))) }
        create(tenant)

        val page = restTemplate.getForEntity("/tenants/${tenant.value}/catalogs/default/texts/granted", String::class.java).body!!

        assertThat(page).contains("text-no-data-types").contains("/default/data-types\"")
    }

    @Test
    fun `saving stores the settings, the data type and the wording together, on the revision it read`() {
        val tenant = tenant("Texts save")
        withCase(tenant)
        create(tenant)
        val body = """
            {"name": "Granted", "description": "When we agree", "tags": [" decision ", ""], "dataType": "epistola:dataType/case",
             "alternatives": [
               {"language": "nl", "content": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text", "text": "Beste "}, {"type": "field", "attrs": {"id": "applicant", "expression": "applicant", "label": "Applicant"}}]}]}},
               {"language": "en", "content": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text", "text": "Dear "}, {"type": "field", "attrs": {"id": "name", "label": "Name"}}]}]}}
             ],
             "expectedRevision": 1}
        """.trimIndent()

        val response = save(tenant, body)

        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.OK)
        val text = stored(tenant)!!
        assertThat(text.dataType).isEqualTo("epistola:dataType/case")
        assertThat(text.alternatives.map { it.language }).containsExactly("nl", "en")
        assertThat(text.resource.tags).containsExactly("decision")
        assertThat(save(tenant, body).statusCode).describedAs("a save over the one just made").isEqualTo(HttpStatus.PRECONDITION_FAILED)
    }

    @Test
    fun `saving refuses wording a text may not hold, as a problem`() {
        val tenant = tenant("Texts refused")
        create(tenant)

        val response = save(
            tenant,
            """{"name": "Granted", "alternatives": [{"language": "nl", "content": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "field", "attrs": {"id": "applicant", "expression": "applicant", "label": "Applicant"}}]}]}}]}""",
        )

        assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(response.headers.contentType?.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue()
        assertThat(response.body).contains("no data type")
    }
}
