// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.applications

import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.apikeys.commands.CreateApiKey
import app.epistola.suite.apikeys.queries.ListApiKeys
import app.epistola.suite.applications.commands.CreateApplication
import app.epistola.suite.applications.queries.GetApplication
import app.epistola.suite.applications.queries.ListApplications
import app.epistola.suite.features.KnownFeatures
import app.epistola.suite.features.commands.SaveFeatureToggle
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.security.TenantRole
import app.epistola.suite.testing.TEST_TENANT_ROLES_HEADER
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.createApiKey
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.util.LinkedMultiValueMap

/**
 * The applications page and its keys (ADR 0054): create an application, create and revoke its keys,
 * narrow what it sees, delete it once its keys are revoked.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ApplicationHandlerTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Test
    fun `the list shows an empty state, and the old api-keys address leads to it`() {
        val tenant = createTenant("Apps empty").id
        assertThat(get("/tenants/$tenant/applications").body).contains("No applications")
        val legacy = get("/tenants/$tenant/api-keys")
        assertThat(legacy.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(legacy.body).contains("No applications")
    }

    @Test
    fun `creating an application leads to its page, with the roles and visibility chosen`() {
        val tenant = createTenant("Apps create").id
        val response = post(
            "/tenants/$tenant/applications",
            htmx = true,
            "name" to "Case system",
            "description" to "Permit letters",
            "roles" to "DOCUMENT_GENERATOR",
        )
        val application = withMediator { ListApplications(tenant).query() }.single()
        assertThat(response.headers.getFirst("HX-Redirect")).isEqualTo("/tenants/$tenant/applications/${application.id}")
        assertThat(application.roles).containsExactly(TenantRole.DOCUMENT_GENERATOR)
        assertThat(application.seesAllDocuments).`as`("an integration sees only its own documents by default").isFalse

        val page = get("/tenants/$tenant/applications/${application.id}").body!!
        assertThat(page).contains("Case system", "Permit letters", "Only its own", "No active keys")
    }

    @Test
    fun `the create dialog offers only the roles the creator holds, and refuses others`() {
        val tenant = createTenant("Apps roles").id
        val roles = "TENANT_ADMINISTRATOR,CONTENT_VIEWER"
        val dialog = get("/tenants/$tenant/applications/new", htmx = true, roles = roles).body!!
        assertThat(dialog).contains("value=\"TENANT_ADMINISTRATOR\"", "value=\"CONTENT_VIEWER\"")
        assertThat(dialog).doesNotContain("value=\"CONTENT_PUBLISHER\"", "value=\"DOCUMENT_GENERATOR\"")
        // The missing roles are explained, not silently left out.
        assertThat(dialog).contains("Only roles you hold yourself are offered.")

        val refused = post("/tenants/$tenant/applications", htmx = true, "name" to "Publisher", "roles" to "CONTENT_PUBLISHER", roles = roles)
        assertThat(refused.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
        assertThat(refused.headers.getFirst("HX-Retarget")).isEqualTo("#create-application-form")
        assertThat(withMediator { ListApplications(tenant).query() }).isEmpty()
    }

    @Test
    fun `a key is created on its application's page and revealed once`() {
        val tenant = createTenant("Apps key").id
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).execute() }

        val dialog = get("/tenants/$tenant/applications/${app.id}/keys/new", htmx = true).body!!
        assertThat(dialog).contains("id=\"create-api-key-dialog\"", "name=\"name\"", "name=\"expiresAt\"")
        assertThat(dialog).`as`("the key takes its application's roles").doesNotContain("name=\"roles\"")

        val created = post("/tenants/$tenant/applications/${app.id}/keys", htmx = true, "name" to "production-2026")
        assertThat(created.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(created.body).contains("epk_", "production-2026")
        assertThat(created.body).`as`("the key list behind the reveal is refreshed").contains("id=\"key-list\"", "hx-swap-oob")

        val keys = withMediator { ListApiKeys(tenant, applicationId = app.id).query() }
        assertThat(keys.single().roles).containsExactly(TenantRole.DOCUMENT_GENERATOR)
    }

    @Test
    fun `the new key form carries the browser's time zone for the expiry day`() {
        val tenant = createTenant("Apps key tz").id
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).execute() }

        val dialog = get("/tenants/$tenant/applications/${app.id}/keys/new", htmx = true).body!!

        assertThat(dialog).contains("<input type=\"hidden\" name=\"tz\" data-browser-tz>")
    }

    @Test
    fun `a key's expiry day starts at midnight in the browser's zone`() {
        val tenant = createTenant("Apps key expiry zone").id
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).execute() }

        post("/tenants/$tenant/applications/${app.id}/keys", htmx = true, "name" to "amsterdam", "expiresAt" to "2026-12-01", "tz" to "Europe/Amsterdam")

        val key = withMediator { ListApiKeys(tenant, applicationId = app.id).query() }.single { it.name == "amsterdam" }
        assertThat(key.expiresAt).isEqualTo(java.time.Instant.parse("2026-11-30T23:00:00Z"))
    }

    @Test
    fun `a key's expiry day starts at midnight UTC without a zone or with one that does not exist`() {
        val tenant = createTenant("Apps key expiry utc").id
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).execute() }

        post("/tenants/$tenant/applications/${app.id}/keys", htmx = true, "name" to "none", "expiresAt" to "2026-12-01")
        post("/tenants/$tenant/applications/${app.id}/keys", htmx = true, "name" to "bogus", "expiresAt" to "2026-12-01", "tz" to "Mars/Olympus")

        val keys = withMediator { ListApiKeys(tenant, applicationId = app.id).query() }
        assertThat(keys.single { it.name == "none" }.expiresAt).isEqualTo(java.time.Instant.parse("2026-12-01T00:00:00Z"))
        assertThat(keys.single { it.name == "bogus" }.expiresAt).isEqualTo(java.time.Instant.parse("2026-12-01T00:00:00Z"))
    }

    @Test
    fun `a key cannot be created for an application with roles the creator does not hold`() {
        val tenant = createTenant("Apps key ceiling").id
        val app = withMediator { CreateApplication(tenant, "Publisher", roles = setOf(TenantRole.CONTENT_PUBLISHER)).execute() }

        val page = get("/tenants/$tenant/applications/${app.id}", roles = "TENANT_ADMINISTRATOR").body!!
        assertThat(page).contains("data-testid=\"api-key-create-withheld\"").doesNotContain("data-testid=\"api-key-create-open\"")

        val refused = post("/tenants/$tenant/applications/${app.id}/keys", htmx = true, "name" to "k", roles = "TENANT_ADMINISTRATOR")
        assertThat(refused.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
        assertThat(withMediator { ListApiKeys(tenant).query() }).isEmpty()
    }

    @Test
    fun `revoking a key removes it from its application's page`() {
        val tenant = createTenant("Apps revoke").id
        val (app, revoked) = withMediator {
            val app = CreateApplication(tenant, "Case system", roles = setOf(TenantRole.CONTENT_VIEWER)).execute()
            CreateApiKey(tenant, "Live key", applicationId = app.id).execute()
            app to CreateApiKey(tenant, "Soon revoked", applicationId = app.id).execute()
        }

        val response = post("/tenants/$tenant/applications/${app.id}/keys/${revoked.apiKey.id}/delete", htmx = true)
        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.body).contains("Live key").doesNotContain("Soon revoked")
        assertThat(withMediator { ListApiKeys(tenant).query() }.first { it.name == "Soon revoked" }.enabled).isFalse
    }

    @Test
    fun `an application is narrowed to its own documents from its page`() {
        val tenant = createTenant("Apps narrow").id
        val legacy = withMediator { createApiKey(tenant, "Legacy", roles = setOf(TenantRole.CONTENT_VIEWER)) }
        val app = legacy.apiKey.application!!.id
        assertThat(get("/tenants/$tenant/applications/$app").body).contains("Every document")

        val response = post("/tenants/$tenant/applications/$app/documents", htmx = false, "seesAllDocuments" to "false")
        assertThat(response.statusCode.is2xxSuccessful).`as`("the redirect lands back on the application").isTrue
        assertThat(withMediator { GetApplication(tenant, app).query() }!!.seesAllDocuments).isFalse
    }

    @Test
    fun `an application is renamed from its page, and a blank name is refused in the dialog`() {
        val tenant = createTenant("Apps rename").id
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.CONTENT_VIEWER)).execute() }
        assertThat(get("/tenants/$tenant/applications/${app.id}").body).contains("data-testid=\"application-edit-open\"")
        assertThat(get("/tenants/$tenant/applications/${app.id}/edit", htmx = true).body)
            .contains("id=\"edit-application-dialog\"", "value=\"Case system\"")
        assertThat(get("/tenants/$tenant/applications/${app.id}/edit").body)
            .`as`("opened at its URL, the page embeds the edit dialog").contains("id=\"edit-application-dialog\"")

        val refused = post("/tenants/$tenant/applications/${app.id}/edit", htmx = true, "name" to " ", "roles" to "CONTENT_VIEWER")
        assertThat(refused.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
        assertThat(refused.headers.getFirst("HX-Retarget")).isEqualTo("#edit-application-form")

        val saved = post(
            "/tenants/$tenant/applications/${app.id}/edit",
            htmx = true,
            "name" to "Zaaksysteem",
            "description" to "Permit letters",
            "roles" to "CONTENT_VIEWER",
        )
        assertThat(saved.headers.getFirst("HX-Redirect")).isEqualTo("/tenants/$tenant/applications/${app.id}")
        val renamed = withMediator { GetApplication(tenant, app.id).query() }!!
        assertThat(renamed.name).isEqualTo("Zaaksysteem")
        assertThat(renamed.description).isEqualTo("Permit letters")
        assertThat(renamed.seesAllDocuments).`as`("what it sees is untouched").isFalse
    }

    @Test
    fun `an application's roles are changed in the edit dialog, offering only what the editor may grant or it holds`() {
        val tenant = createTenant("Apps edit roles").id
        val app = withMediator {
            CreateApplication(tenant, "Publisher", roles = setOf(TenantRole.CONTENT_VIEWER, TenantRole.CONTENT_PUBLISHER)).execute()
        }
        val editor = "TENANT_ADMINISTRATOR,CONTENT_VIEWER"
        val dialog = get("/tenants/$tenant/applications/${app.id}/edit", htmx = true, roles = editor).body!!
        assertThat(dialog).contains("value=\"CONTENT_PUBLISHER\"", "value=\"CONTENT_VIEWER\"", "value=\"TENANT_ADMINISTRATOR\"")
        assertThat(dialog).`as`("a role neither held by the editor nor by the application is not offered").doesNotContain("value=\"DOCUMENT_GENERATOR\"")

        val empty = post("/tenants/$tenant/applications/${app.id}/edit", htmx = true, "name" to "Publisher", roles = editor)
        assertThat(empty.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
        assertThat(empty.body).contains("Select at least one role")

        val saved = post("/tenants/$tenant/applications/${app.id}/edit", htmx = true, "name" to "Publisher", "roles" to "CONTENT_VIEWER", roles = editor)
        assertThat(saved.headers.getFirst("HX-Redirect")).isEqualTo("/tenants/$tenant/applications/${app.id}")
        assertThat(withMediator { GetApplication(tenant, app.id).query() }!!.roles).containsExactly(TenantRole.CONTENT_VIEWER)
    }

    @Test
    fun `a narrowed application is given the unattributed documents, taking them from their owner`() {
        val tenant = createTenant("Apps unattributed").id
        val (case, registry) = withMediator {
            CreateApplication(tenant, "Case system", roles = setOf(TenantRole.CONTENT_VIEWER)).execute() to
                CreateApplication(tenant, "Registry", roles = setOf(TenantRole.CONTENT_VIEWER)).execute()
        }
        post("/tenants/$tenant/applications/${case.id}/unattributed-documents", htmx = false, "owns" to "true")
        assertThat(withMediator { GetApplication(tenant, case.id).query() }!!.ownsUnattributedDocuments).isTrue
        assertThat(get("/tenants/$tenant/applications/${case.id}").body).contains("Owns unattributed documents", "Give them up")

        val registryPage = get("/tenants/$tenant/applications/${registry.id}").body!!
        assertThat(registryPage).`as`("names the current owner").contains("They belong to", "Case system")

        post("/tenants/$tenant/applications/${registry.id}/unattributed-documents", htmx = false, "owns" to "true")
        assertThat(withMediator { ListApplications(tenant).query() }.filter { it.ownsUnattributedDocuments }.map { it.id })
            .containsExactly(registry.id)
    }

    @Test
    fun `an application that sees every document is not offered the unattributed documents`() {
        val tenant = createTenant("Apps unattributed wide").id
        val legacy = withMediator { createApiKey(tenant, "Legacy", roles = setOf(TenantRole.CONTENT_VIEWER)) }
        assertThat(get("/tenants/$tenant/applications/${legacy.apiKey.application!!.id}").body)
            .doesNotContain("data-testid=\"application-unattributed-toggle\"")
    }

    @Test
    fun `delete is offered only once every key is revoked`() {
        val tenant = createTenant("Apps delete").id
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.CONTENT_VIEWER)).execute() }
        val key = withMediator { CreateApiKey(tenant, "k", applicationId = app.id).execute() }

        assertThat(get("/tenants/$tenant/applications/${app.id}").body)
            .contains("Revoke this application&#39;s active keys before deleting it")
            .doesNotContain("data-testid=\"application-delete-submit\"")

        post("/tenants/$tenant/applications/${app.id}/keys/${key.apiKey.id}/delete", htmx = true)
        assertThat(get("/tenants/$tenant/applications/${app.id}").body).contains("data-testid=\"application-delete-submit\"")

        val deleted = post("/tenants/$tenant/applications/${app.id}/delete", htmx = false)
        assertThat(deleted.statusCode.is2xxSuccessful).isTrue
        assertThat(withMediator { GetApplication(tenant, app.id).query() }).isNull()
    }

    @Test
    fun `another tenant's application is not found`() {
        val tenant = createTenant("Apps mine").id
        val other = createTenant("Apps other").id
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.CONTENT_VIEWER)).execute() }
        assertThat(get("/tenants/$other/applications/${app.id}").statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `an application's form return addresses are set on its page, one per line, and stored normalised`() {
        val tenant = createTenant("Apps return urls").id
        withMediator { SaveFeatureToggle(tenant, KnownFeatures.INTERACTIVE_GENERATION, true).execute() }
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).execute() }

        val page = get("/tenants/$tenant/applications/${app.id}").body!!
        assertThat(page).contains("data-testid=\"return-urls-edit\"", "data-testid=\"return-urls-empty\"", "https://suite.test", "always allowed")
        assertThat(get("/tenants/$tenant/applications/${app.id}/return-urls", htmx = true).body).contains("id=\"return-urls-form\"", "name=\"urls\"")

        val saved = post("/tenants/$tenant/applications/${app.id}/return-urls", htmx = true, "urls" to "https://Cases.Example.org/zaken/\n\n  https://portal.example.org  \n")
        assertThat(saved.headers.getFirst("HX-Redirect")).isEqualTo("/tenants/$tenant/applications/${app.id}")
        assertThat(withMediator { GetApplication(tenant, app.id).query() }!!.allowedReturnUrls)
            .containsExactly("https://cases.example.org/zaken", "https://portal.example.org")
        assertThat(get("/tenants/$tenant/applications/${app.id}").body).contains("https://cases.example.org/zaken").doesNotContain("return-urls-empty")
    }

    @Test
    fun `an address forms cannot return to is refused in the dialog, and nothing is stored`() {
        val tenant = createTenant("Apps return urls refused").id
        withMediator { SaveFeatureToggle(tenant, KnownFeatures.INTERACTIVE_GENERATION, true).execute() }
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).execute() }

        val refused = post("/tenants/$tenant/applications/${app.id}/return-urls", htmx = true, "urls" to "https://cases.example.org\nhttps://cases.example.org/zaken?tab=1")

        assertThat(refused.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
        assertThat(refused.body).contains("is not an address forms can return to")
        assertThat(withMediator { GetApplication(tenant, app.id).query() }!!.allowedReturnUrls).isEmpty()
    }

    @Test
    fun `without the feature the page says why there is nothing to set, and only managers may set it`() {
        val tenant = createTenant("Apps return urls off").id
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).execute() }

        val page = get("/tenants/$tenant/applications/${app.id}").body!!
        assertThat(page).contains("data-testid=\"return-urls-withheld\"", "Interactive generation (alpha) is off").doesNotContain("data-testid=\"return-urls-edit\"")

        withMediator { SaveFeatureToggle(tenant, KnownFeatures.INTERACTIVE_GENERATION, true).execute() }
        val viewer = post("/tenants/$tenant/applications/${app.id}/return-urls", htmx = true, "urls" to "https://cases.example.org", roles = "CONTENT_VIEWER")
        assertThat(viewer.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(withMediator { GetApplication(tenant, app.id).query() }!!.allowedReturnUrls).isEmpty()
    }

    @Test
    fun `whose pages may show an application's forms is set on its page, as origins, and only by managers`() {
        val tenant = createTenant("Apps embed origins").id
        val app = withMediator { CreateApplication(tenant, "Case system", roles = setOf(TenantRole.DOCUMENT_GENERATOR)).execute() }
        val url = "/tenants/$tenant/applications/${app.id}"
        fun stored() = withMediator { GetApplication(tenant, app.id).query() }!!.allowedEmbedOrigins

        assertThat(get(url).body).contains("data-testid=\"embed-origins-withheld\"").doesNotContain("data-testid=\"embed-origins-edit\"")

        withMediator { SaveFeatureToggle(tenant, KnownFeatures.INTERACTIVE_GENERATION, true).execute() }
        assertThat(get(url).body).contains("data-testid=\"embed-origins-edit\"", "data-testid=\"embed-origins-empty\"").doesNotContain("embed-origins-insecure")
        assertThat(get("$url/embed-origins", htmx = true).body).contains("id=\"embed-origins-form\"", "name=\"origins\"")

        val refused = post("$url/embed-origins", htmx = true, "origins" to "https://cases.example.org\nhttps://portal.example.org/zaken")
        assertThat(refused.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
        assertThat(refused.body).contains("https://portal.example.org/zaken is not an address that can show a form")
        for (http in listOf("http://cases.example.org", "http://localhost:8080")) {
            assertThat(post("$url/embed-origins", htmx = true, "origins" to http).body).`as`(http).contains("$http is not an address that can show a form")
        }
        assertThat(post("$url/embed-origins", htmx = true, "origins" to "https://cases.example.org", roles = "CONTENT_VIEWER").statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(stored()).isEmpty()

        val saved = post("$url/embed-origins", htmx = true, "origins" to "https://Portal.Example.org:443/\n\n  https://cases.example.org  \nhttps://portal.example.org\n")
        assertThat(saved.headers.getFirst("HX-Redirect")).isEqualTo(url)
        assertThat(stored()).containsExactly("https://cases.example.org", "https://portal.example.org")
        assertThat(get(url).body).contains("<code>https://portal.example.org</code>").doesNotContain("embed-origins-empty")
    }

    private fun get(url: String, htmx: Boolean = false, roles: String? = null): ResponseEntity<String> = restTemplate.exchange(url, HttpMethod.GET, HttpEntity<Void>(headers(htmx, roles)), String::class.java)

    private fun post(url: String, htmx: Boolean, vararg fields: Pair<String, String>, roles: String? = null): ResponseEntity<String> {
        val form = LinkedMultiValueMap<String, String>().apply { fields.forEach { (k, v) -> add(k, v) } }
        val headers = headers(htmx, roles).apply { contentType = MediaType.APPLICATION_FORM_URLENCODED }
        return restTemplate.postForEntity(url, HttpEntity(form, headers), String::class.java)
    }

    private fun headers(htmx: Boolean, roles: String?) = HttpHeaders().apply {
        if (htmx) set("HX-Request", "true")
        if (roles != null) set(TEST_TENANT_ROLES_HEADER, roles)
    }
}
