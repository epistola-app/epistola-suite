// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog

import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.attributes.commands.CreateAttributeDefinition
import app.epistola.suite.attributes.queries.ListAttributeDefinitions
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.releases.CatalogReleaseRef
import app.epistola.suite.catalog.releases.CatalogReleaseStatus
import app.epistola.suite.catalog.releases.CreateCatalogDraft
import app.epistola.suite.catalog.releases.DraftRef
import app.epistola.suite.catalog.releases.ListCatalogReleases
import app.epistola.suite.common.ids.AttributeId
import app.epistola.suite.common.ids.AttributeKey
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.commands.CreateStencil
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.UpdateDocumentTemplate
import app.epistola.suite.templates.queries.GetDocumentTemplate
import app.epistola.suite.templates.queries.variants.GetVariantContent
import app.epistola.suite.templates.queries.variants.GetVariantSummaries
import app.epistola.suite.tenants.Tenant
import app.epistola.suite.tenants.commands.SetTenantDefaultTheme
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withRequiredDataExample
import app.epistola.suite.themes.commands.CreateTheme
import app.epistola.suite.themes.commands.UpdateTheme
import app.epistola.suite.themes.queries.GetTheme
import org.assertj.core.api.Assertions.assertThat
import org.jdbi.v3.core.Jdbi
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.util.LinkedMultiValueMap
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * The drafts of a catalog in the UI (contract ADR 0002, amendment 2): parallel work travels in the
 * catalog's path segment (`letters@<draft id>`), the plain segment is the next version, the catalog
 * page and the content pages work on the draft the segment names, and only the next version is
 * published.
 */
class CatalogDraftsHandlerHtmxTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    @Autowired
    private lateinit var jdbi: Jdbi

    private val letters = CatalogKey.of("letters")

    private fun catalogId(tenant: Tenant) = testCatalog(TenantId(tenant.id), letters)

    private fun brand(tenant: Tenant) = ThemeId(ThemeKey.of("brand"), catalogId(tenant))

    private fun invoice(tenant: Tenant) = TemplateId(TemplateKey.of("invoice"), catalogId(tenant))

    private fun at(tenant: Tenant, draft: DraftRef) = CatalogReleaseRef(testCatalog(tenant.id, letters), draft)

    private fun next(tenant: Tenant) = at(tenant, DraftRef.Next)

    /** `letters` (brand theme, invoice template) released as 1.0.0; its next version continues on it. */
    private fun released(tenant: Tenant) = withMediator {
        CreateCatalog(tenantKey = tenant.id, id = letters, name = "Letters").execute()
        CreateTheme(brand(tenant), "Brand", catalogVersion = null).execute()
        CreateDocumentTemplate(invoice(tenant), "Invoice", catalogVersion = null).execute().withRequiredDataExample()
        MarkCatalogReady(testCatalog(tenant.id, letters), catalogVersion = null).execute()
        ReleaseCatalogDraft(testCatalog(tenant.id, letters), "1.0.0", catalogVersion = null).execute()
    }

    /** [released], then parallel work "Redesign", and the invoice named differently in each; its id. */
    private fun withRedesign(tenant: Tenant): String {
        released(tenant)
        return withMediator {
            val work = CreateCatalogDraft(testCatalog(tenant.id, letters), "Redesign").execute().versionId
            UpdateDocumentTemplate(invoice(tenant), name = "Invoice, fixed", catalogVersion = next(tenant)).execute()
            UpdateDocumentTemplate(invoice(tenant), name = "Invoice redesigned", catalogVersion = at(tenant, DraftRef.Id(work))).execute()
            work
        }
    }

    private fun drafts(tenant: Tenant) = withMediator { ListCatalogReleases(testCatalog(tenant.id, letters), CatalogReleaseStatus.DRAFT).query() }.map { it.label }

    @Test
    fun `the next version's page says it is numbered when published, and the Versions page offers parallel work`() = fixture {
        lateinit var tenant: Tenant
        given {
            tenant = tenant("Drafts One")
            released(tenant)
        }
        whenever { get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/draft") to get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/releases") }
        then {
            val (draft, catalog) = result<Pair<ResponseEntity<String>, ResponseEntity<String>>>()
            assertThat(draft.body!!).contains("has no number until it is published").doesNotContain("catalog-renumber-open")
            assertThat(catalog.body!!).contains("data-testid=\"catalog-draft-new\"").contains("Start parallel work")
        }
    }

    @Test
    fun `with parallel work the Versions page lists both, and a draft's page works on the one its segment names`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Picker")
            work = withRedesign(tenant)
        }
        whenever {
            val catalog = get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/releases").body!!
            // The next version is linked plainly, parallel work by its id.
            assertThat(catalog).contains("href=\"/tenants/${tenant.id}/catalogs/${tenant.id}/letters/draft\"")
            assertThat(catalog).contains("href=\"/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/draft\"").contains(">Redesign<")
            get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/draft")
        }
        then {
            val body = result<ResponseEntity<String>>().body!!
            assertThat(body).contains("<span id=\"page-title-text\">Redesign</span>")
            assertThat(body).contains("data-testid=\"catalog-parallel-hint\"")
            // Its resources link into the draft, and its actions act on it.
            assertThat(body).contains("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/templates/invoice")
            assertThat(body).contains("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/drafts/discard")
            assertThat(body).`as`("parallel work is published on its own").contains("data-testid=\"catalog-release-open\"")
        }
    }

    @Test
    fun `a draft the catalog does not have is not found, and a number names no draft`() = fixture {
        lateinit var tenant: Tenant
        given {
            tenant = tenant("Drafts Unknown")
            released(tenant)
        }
        whenever { get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@nosuchdft/templates/invoice") to get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@1.0.1/templates/invoice") }
        then {
            val (unknown, number) = result<Pair<ResponseEntity<String>, ResponseEntity<String>>>()
            assertThat(unknown.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
            assertThat(number.statusCode).`as`("a draft has no number: an old link finds nothing").isEqualTo(HttpStatus.NOT_FOUND)
        }
    }

    @Test
    fun `the template page in parallel work shows its template, under the banner, and links stay in it`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Template")
            work = withRedesign(tenant)
        }
        whenever { get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/templates/invoice") }
        then {
            val body = result<ResponseEntity<String>>().body!!
            assertThat(body).contains("Invoice redesigned").doesNotContain("Invoice, fixed")
            assertThat(body).contains("data-testid=\"catalog-parallel-banner\"").contains("data-draft=\"$work\"")
            assertThat(body).contains("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/templates/invoice/settings")
            assertThat(body).contains("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/templates/invoice/variants/initial/editor")
        }
    }

    @Test
    fun `switching versions lands on the same page in the other version`() {
        lateinit var tenant: Tenant
        lateinit var work: String
        fixture {
            given {
                tenant = tenant("Drafts Switch")
                work = withRedesign(tenant)
            }
        }
        fun switch(to: String, from: String?, htmx: Boolean = false): ResponseEntity<String> = restTemplate.exchange(
            // A URI, so the encoded `from` is not encoded twice.
            java.net.URI.create(restTemplate.rootUri + "/tenants/${tenant.id}/catalogs/$to/switch" + (from?.let { "?from=" + java.net.URLEncoder.encode(it, Charsets.UTF_8) } ?: "")),
            HttpMethod.GET,
            HttpEntity<Void>(HttpHeaders().apply { if (htmx) set("HX-Request", "true") }),
            String::class.java,
        )

        val boosted = switch("letters@$work", "/tenants/${tenant.id}/catalogs/${tenant.id}/letters/templates/invoice", htmx = true)
        assertThat(boosted.headers.getFirst("HX-Redirect")).isEqualTo("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/templates/invoice")
        assertThat(switch("letters", "/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/templates", htmx = true).headers.getFirst("HX-Redirect"))
            .isEqualTo("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/templates")
        assertThat(switch("letters@$work", "https://evil.example/", htmx = true).headers.getFirst("HX-Redirect"))
            .`as`("never anywhere else: the version's overview").isEqualTo("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/draft")
        assertThat(switch("letters@$work", "/tenants/${tenant.id}/catalogs/${tenant.id}/letters/templates/invoice").statusCode.is2xxSuccessful)
            .`as`("without htmx, a redirect the browser follows").isTrue()

        // A page the other version does not have leads to that section of it, not a dead end.
        val missing = restTemplate.exchange(
            "/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/templates/no-such-template",
            HttpMethod.GET,
            HttpEntity<Void>(HttpHeaders().apply { accept = listOf(MediaType.TEXT_HTML) }),
            String::class.java,
        )
        assertThat(missing.statusCode.value()).isEqualTo(404)
        assertThat(missing.body).contains("Not in this release").contains("Templates in this release")
            .contains("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/templates")
    }

    @Test
    fun `the plain template page is the next version, and offers parallel work once there is some`() = fixture {
        lateinit var tenant: Tenant
        lateinit var several: String
        lateinit var work: String
        given {
            tenant = tenant("Drafts Template Plain")
            released(tenant)
        }
        whenever {
            val one = get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/templates/invoice").body!!
            work = withMediator { CreateCatalogDraft(testCatalog(tenant.id, letters), "Redesign").execute().versionId }
            withMediator { UpdateDocumentTemplate(invoice(tenant), name = "Invoice redesigned", catalogVersion = at(tenant, DraftRef.Id(work))).execute() }
            several = get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/templates/invoice").body!!
            one
        }
        then {
            // The context bar names the version; its menu offers the parallel work.
            assertThat(result<String>()).contains("data-testid=\"ws-crumb-version\"").contains(">Next release<")
                .doesNotContain("/templates/letters@")
            assertThat(several).doesNotContain("Invoice redesigned").contains("data-testid=\"ws-version-link\"").contains("/catalogs/${tenant.id}/letters@$work/switch")
        }
    }

    @Test
    fun `the editor saves the variant into the draft its route names`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Save")
            work = withRedesign(tenant)
        }
        whenever {
            val variant = VariantId(VariantKey.INITIAL, invoice(tenant))
            val model = withMediator { GetVariantContent(variant, catalogVersion = at(tenant, DraftRef.Id(work))).query() }!!
            val json = objectMapper.writeValueAsString(mapOf("templateModel" to model.copy(documentStylesOverride = mapOf("color" to "#123456"))))
            send(HttpMethod.PUT, "/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/templates/invoice/variants/initial/content", json)
        }
        then {
            assertThat(result<ResponseEntity<String>>().statusCode).isEqualTo(HttpStatus.OK)
            val variant = VariantId(VariantKey.INITIAL, invoice(tenant))
            assertThat(withMediator { GetVariantContent(variant, catalogVersion = at(tenant, DraftRef.Id(work))).query() }!!.documentStylesOverride).containsEntry("color", "#123456")
            assertThat(withMediator { GetVariantContent(variant, catalogVersion = next(tenant)).query() }!!.documentStylesOverride.orEmpty()).doesNotContainKey("color")
        }
    }

    @Test
    fun `saving through a draft that was released meanwhile is refused as released, so the editor offers the next draft`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Save Released")
            work = withRedesign(tenant)
            // Someone releases the parallel work while the editor still has it open (ADR 0036).
            withMediator {
                MarkCatalogReady(testCatalog(tenant.id, letters), catalogVersion = at(tenant, DraftRef.Id(work))).execute()
                ReleaseCatalogDraft(testCatalog(tenant.id, letters), version = "2.0.0", catalogVersion = at(tenant, DraftRef.Id(work))).execute()
            }
        }
        whenever {
            val variant = VariantId(VariantKey.INITIAL, invoice(tenant))
            val model = withMediator { GetVariantContent(variant, catalogVersion = next(tenant)).query() }!!
            val json = objectMapper.writeValueAsString(mapOf("templateModel" to model.copy(documentStylesOverride = mapOf("color" to "#654321"))))
            send(HttpMethod.PUT, "/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/templates/invoice/variants/initial/content", json)
        }
        then {
            val response = result<ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.CONFLICT)
            assertThat(response.body).contains("catalog-version-released").contains("open the next draft")
        }
    }

    @Test
    fun `a theme saved from its page in parallel work changes only that work`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Theme")
            work = withRedesign(tenant)
        }
        whenever {
            val page = get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/themes/brand").body!!
            assertThat(page).contains("\"catalogSegment\": \"${tenant.id}/letters@$work\"")
            send(HttpMethod.PATCH, "/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/themes/brand", """{"name":"Brand redesigned"}""")
        }
        then {
            assertThat(result<ResponseEntity<String>>().statusCode).isEqualTo(HttpStatus.OK)
            assertThat(withMediator { GetTheme(brand(tenant), catalogVersion = at(tenant, DraftRef.Id(work))).query() }!!.name).isEqualTo("Brand redesigned")
            assertThat(withMediator { GetTheme(brand(tenant), catalogVersion = next(tenant)).query() }!!.name).isEqualTo("Brand")
        }
    }

    @Test
    fun `a theme saved through work released meanwhile is refused as released, so its editor offers the next draft`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Theme Released")
            work = withRedesign(tenant)
            withMediator {
                MarkCatalogReady(testCatalog(tenant.id, letters), catalogVersion = at(tenant, DraftRef.Id(work))).execute()
                ReleaseCatalogDraft(testCatalog(tenant.id, letters), version = "2.0.0", catalogVersion = at(tenant, DraftRef.Id(work))).execute()
            }
        }
        whenever {
            send(HttpMethod.PATCH, "/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/themes/brand", """{"name":"Brand redesigned"}""")
        }
        then {
            val response = result<ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.CONFLICT)
            assertThat(response.body).contains("catalog-version-released").contains("open the next draft")
        }
    }

    @Test
    fun `a stencil saved through work released meanwhile is refused as released, so the editor offers the next draft`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Stencil Released")
            work = withRedesign(tenant)
            withMediator {
                CreateStencil(StencilId(StencilKey.of("footer"), catalogId(tenant)), "Footer", catalogVersion = at(tenant, DraftRef.Id(work))).execute()
                MarkCatalogReady(testCatalog(tenant.id, letters), catalogVersion = at(tenant, DraftRef.Id(work))).execute()
                ReleaseCatalogDraft(testCatalog(tenant.id, letters), version = "2.0.0", catalogVersion = at(tenant, DraftRef.Id(work))).execute()
            }
        }
        whenever {
            send(HttpMethod.PUT, "/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/stencils/footer/content", """{"content":{"modelVersion":1,"root":"r","nodes":{"r":{"id":"r","type":"root","slots":["s"]}},"slots":{"s":{"id":"s","nodeId":"r","name":"children","children":[]}},"themeRef":{"type":"inherit"}}}""")
        }
        then {
            val response = result<ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.CONFLICT)
            assertThat(response.body).contains("catalog-version-released").contains("open the next draft")
        }
    }

    @Test
    fun `a stencil page in parallel work shows the work's stencil`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Stencil")
            work = withRedesign(tenant)
            withMediator { CreateStencil(StencilId(StencilKey.of("footer"), catalogId(tenant)), "Footer", catalogVersion = at(tenant, DraftRef.Id(work))).execute() }
        }
        whenever {
            val inWork = get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/stencils/footer")
            val current = get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/stencils/footer")
            inWork to current
        }
        then {
            val (inWork, current) = result<Pair<ResponseEntity<String>, ResponseEntity<String>>>()
            assertThat(inWork.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(inWork.body).contains("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/stencils/footer/ready")
            assertThat(current.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        }
    }

    @Test
    fun `the attributes list filtered to parallel work lists its attributes, and creating there lands in it`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Attributes")
            work = withRedesign(tenant)
            withMediator { CreateAttributeDefinition(AttributeId(AttributeKey.of("tone"), catalogId(tenant)), "Tone", catalogVersion = at(tenant, DraftRef.Id(work))).execute() }
        }
        whenever {
            val list = get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/attributes").body!!
            assertThat(list).contains("Tone")
            assertThat(get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/attributes").body!!).doesNotContain(">Tone<")
            val dialog = getHtmx("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/attributes/new").body!!
            assertThat(dialog).contains("/catalogs/${tenant.id}/letters@$work/attributes\"")
            postForm("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/attributes", mapOf("catalog" to "letters@$work", "slug" to "mood", "displayName" to "Mood"))
        }
        then {
            val response = result<ResponseEntity<String>>()
            assertThat(response.headers["HX-Location"].orEmpty().joinToString()).contains("/catalogs/${tenant.id}/letters@$work/attributes")
            val inWork = withMediator { ListAttributeDefinitions(TenantId(tenant.id), catalog = testCatalog(TenantId(tenant.id), letters), catalogVersion = at(tenant, DraftRef.Id(work))).query() }.map { it.id.value }
            val current = withMediator { ListAttributeDefinitions(TenantId(tenant.id), catalog = testCatalog(TenantId(tenant.id), letters), catalogVersion = null).query() }.map { it.id.value }
            assertThat(inWork).contains("mood", "tone")
            assertThat(current).doesNotContain("mood", "tone")
        }
    }

    @Test
    fun `Start parallel work opens it and lands on it, starting from a published version when asked, and a name in use is refused on the field`() = fixture {
        lateinit var tenant: Tenant
        given {
            tenant = tenant("Drafts Create")
            released(tenant)
        }
        whenever {
            val dialog = getHtmx("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/drafts/new").body!!
            assertThat(dialog).contains("data-testid=\"create-draft-name\"").contains("data-testid=\"create-draft-from\"").contains("value=\"1.0.0\"")
            assertThat(getHtmx("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/drafts/new?from=1.0.0").body!!).`as`("opened on a published version")
                .contains("value=\"1.0.0\" selected")
            postForm("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/drafts", mapOf("name" to "Redesign"), target = "create-draft-form")
            val refused = postForm("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/drafts", mapOf("name" to "redesign"), target = "create-draft-form")
            assertThat(refused.statusCode.value()).isEqualTo(422)
            assertThat(refused.body).contains("data-testid=\"create-draft-error\"").contains("Other work is called that already")
            postForm("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/drafts", mapOf("name" to "From one", "from" to "1.0.0"), target = "create-draft-form")
        }
        then {
            val response = result<ResponseEntity<String>>()
            val fromOne = withMediator { ListCatalogReleases(testCatalog(tenant.id, letters)).query() }.single { it.name == "From one" }
            assertThat(fromOne.base).isEqualTo("1.0.0")
            assertThat(drafts(tenant)).containsExactly("Next release", "Redesign", "From one")
            assertThat(response.headers["HX-Location"]).containsExactly("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@${fromOne.versionId}/draft")
        }
    }

    @Test
    fun `discarding parallel work removes it and lands on the catalog`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Discard")
            work = withRedesign(tenant)
        }
        whenever { postForm("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/drafts/discard", emptyMap(), htmx = false) }
        then {
            val response = result<ResponseEntity<String>>()
            // A 303 to the catalog page; the test client may follow it.
            if (response.statusCode.is3xxRedirection) {
                assertThat(response.headers.location.toString()).endsWith("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/browse")
            } else {
                assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            }
            assertThat(drafts(tenant)).containsExactly("Next release")
            assertThat(withMediator { GetDocumentTemplate(invoice(tenant), catalogVersion = null).query() }!!.name).`as`("the next version is untouched").isEqualTo("Invoice, fixed")
        }
    }

    @Test
    fun `discarding the next version throws its changes away and starts it again on the latest release`() = fixture {
        lateinit var tenant: Tenant
        given {
            tenant = tenant("Drafts Discard Next")
            withRedesign(tenant)
        }
        whenever { postForm("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/drafts/discard", emptyMap(), htmx = false) }
        then {
            assertThat(drafts(tenant)).containsExactly("Next release", "Redesign")
            assertThat(withMediator { GetDocumentTemplate(invoice(tenant), catalogVersion = null).query() }!!.name).isEqualTo("Invoice")
        }
    }

    @Test
    fun `discarding the next version while it alone holds the tenant's default theme is refused on its page`() = fixture {
        lateinit var tenant: Tenant
        given {
            tenant = tenant("Drafts Discard Held")
            withRedesign(tenant)
            withMediator {
                CreateTheme(ThemeId(ThemeKey.of("seasonal"), catalogId(tenant)), "Seasonal", catalogVersion = null).execute()
                SetTenantDefaultTheme(tenant.id, testCatalog(tenant.id, letters), ThemeKey.of("seasonal")).execute()
            }
        }
        whenever { postForm("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/drafts/discard", emptyMap(), htmx = false) }
        then {
            val response = result<ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("data-testid=\"catalog-next-release-error\"")
                .contains("the tenant&#39;s default theme (theme letters/seasonal)")
            assertThat(withMediator { GetTheme(ThemeId(ThemeKey.of("seasonal"), catalogId(tenant)), catalogVersion = null).query() }).`as`("nothing was discarded").isNotNull
        }
    }

    @Test
    fun `parallel work is published on its own, numbered from its base, and the next version is left as it was`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Release")
            work = withRedesign(tenant)
        }
        whenever {
            val dialog = getHtmx("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/release").body!!
            assertThat(dialog).`as`("a fix against the release it started from").contains("value=\"1.0.1\"")
            postForm("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/release", mapOf("version" to "1.0.1"))
        }
        then {
            assertThat(result<ResponseEntity<String>>().headers["HX-Location"]).containsExactly("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/browse")
            assertThat(drafts(tenant)).`as`("the work became the release").containsExactly("Next release")
            assertThat(withMediator { GetTheme(brand(tenant), catalogVersion = null).query() }!!.name).`as`("the next version is left as it was").isEqualTo("Brand")
        }
    }

    @Test
    fun `publishing a fix to an older line says the number it gets, from its own base, not the latest release`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Older Line")
            work = withRedesign(tenant) // from 1.0.0
            withMediator {
                MarkCatalogReady(testCatalog(tenant.id, letters), catalogVersion = null).execute()
                ReleaseCatalogDraft(testCatalog(tenant.id, letters), version = "2.0.0", catalogVersion = null).execute()
            }
        }
        whenever { getHtmx("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/release").body!! }
        then {
            val dialog = result<String>()
            assertThat(dialog).contains("It will be published as <strong>v1.0.1</strong>")
            assertThat(dialog).`as`("not the patch after 2.0.0").contains("value=\"1.0.1\"").doesNotContain("value=\"2.0.1\"")
        }
    }

    @Test
    fun `publishing parallel work can let everyday work continue from it, keeping the old next version by name`() = fixture {
        lateinit var tenant: Tenant
        lateinit var work: String
        given {
            tenant = tenant("Drafts Continue")
            work = withRedesign(tenant)
            withMediator {
                MarkCatalogReady(testCatalog(tenant.id, letters), catalogVersion = null).execute()
                ReleaseCatalogDraft(testCatalog(tenant.id, letters), catalogVersion = null).execute() // 1.0.1, which the work does not contain
            }
        }
        whenever {
            val dialog = getHtmx("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/release").body!!
            assertThat(dialog).contains("data-testid=\"publish-afterwards\"").contains("value=\"Next release before Redesign\"")
            val publish = mapOf("version" to "1.0.2", "acknowledgedBehind" to "1.0.1", "afterwards" to "keep")
            val refused = postForm("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/release", publish + ("keepAs" to ""))
            assertThat(refused.statusCode.value()).`as`("a refusal is not a success").isEqualTo(422)
            assertThat(refused.body).contains("Give the current next release a name")
            postForm("/tenants/${tenant.id}/catalogs/${tenant.id}/letters@$work/release", publish + ("keepAs" to "Old"))
        }
        then {
            assertThat(result<ResponseEntity<String>>().headers["HX-Location"]).containsExactly("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/browse")
            assertThat(drafts(tenant)).containsExactlyInAnyOrder("Next release", "Old")
            assertThat(withMediator { GetDocumentTemplate(invoice(tenant), catalogVersion = null).query() }!!.name).`as`("everyday work continues from the redesign").isEqualTo("Invoice redesigned")
        }
    }

    @Test
    fun `a release exports with what it uses as one archive`() = fixture {
        lateinit var tenant: Tenant
        given {
            tenant = tenant("Drafts Fat Export")
            released(tenant)
        }
        whenever { restTemplate.getForEntity("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/export?version=1.0.0&includeDependencies=true", ByteArray::class.java) }
        then {
            val response = result<ResponseEntity<ByteArray>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.headers.getFirst("Content-Disposition")).contains("letters-1.0.0-with-dependencies.zip")
            // One catalog archive, whose release carries the releases it pins (none here beside system).
            val names = java.util.zip.ZipInputStream(response.body!!.inputStream()).use { zip -> generateSequence { zip.nextEntry }.map { it.name }.toList() }
            assertThat(names).contains("catalog.json")
            assertThat(get("/tenants/${tenant.id}/catalogs/${tenant.id}/letters/releases/1.0.0").body!!).contains("data-testid=\"release-export-with-dependencies\"")
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────

    private fun get(url: String): ResponseEntity<String> = restTemplate.getForEntity(url, String::class.java)

    private fun getHtmx(url: String): ResponseEntity<String> = restTemplate.exchange(
        url,
        HttpMethod.GET,
        HttpEntity<Void>(HttpHeaders().apply { set("HX-Request", "true") }),
        String::class.java,
    )

    /** A JSON save as the editor sends it (`editor-boot.js`): its `Accept` asks for a problem body on failure. */
    private fun send(method: HttpMethod, url: String, json: String): ResponseEntity<String> = restTemplate.exchange(
        url,
        method,
        HttpEntity(
            json,
            HttpHeaders().apply {
                contentType = MediaType.APPLICATION_JSON
                accept = listOf(MediaType.APPLICATION_JSON)
            },
        ),
        String::class.java,
    )

    private fun postForm(url: String, fields: Map<String, String>, target: String? = null, htmx: Boolean = true): ResponseEntity<String> {
        val headers = HttpHeaders().apply {
            contentType = MediaType.APPLICATION_FORM_URLENCODED
            if (htmx) set("HX-Request", "true")
            if (target != null) set("HX-Target", target)
        }
        val form = LinkedMultiValueMap<String, String>().apply { fields.forEach { (k, v) -> add(k, v) } }
        return restTemplate.postForEntity(url, HttpEntity(form, headers), String::class.java)
    }
}
