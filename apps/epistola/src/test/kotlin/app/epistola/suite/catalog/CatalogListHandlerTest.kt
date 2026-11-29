// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog

import app.epistola.catalog.protocol.AttributeAssignment
import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.assets.AssetMediaType
import app.epistola.suite.assets.commands.UploadAsset
import app.epistola.suite.attributes.commands.CreateAttributeDefinition
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.ExportCatalogZip
import app.epistola.suite.catalog.commands.InstallFromCatalog
import app.epistola.suite.catalog.commands.MarkCatalogReady
import app.epistola.suite.catalog.commands.RegisterCatalog
import app.epistola.suite.catalog.commands.ReleaseCatalogDraft
import app.epistola.suite.catalog.commands.UpdateCatalogMetadata
import app.epistola.suite.catalog.queries.GetCatalog
import app.epistola.suite.catalog.queries.GetCatalogEditability
import app.epistola.suite.catalog.queries.ListCatalogs
import app.epistola.suite.common.ids.AttributeId
import app.epistola.suite.common.ids.AttributeKey
import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.common.ids.StencilId
import app.epistola.suite.common.ids.StencilKey
import app.epistola.suite.common.ids.StencilVersionId
import app.epistola.suite.common.ids.TemplateId
import app.epistola.suite.common.ids.TemplateKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.ThemeId
import app.epistola.suite.common.ids.ThemeKey
import app.epistola.suite.common.ids.VariantId
import app.epistola.suite.common.ids.VariantKey
import app.epistola.suite.common.ids.VersionId
import app.epistola.suite.common.ids.VersionKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.stencils.commands.CreateStencil
import app.epistola.suite.templates.commands.CreateDocumentTemplate
import app.epistola.suite.templates.commands.variants.UpdateVariantContent
import app.epistola.suite.templates.model.Node
import app.epistola.suite.templates.model.Slot
import app.epistola.suite.templates.model.TemplateDocument
import app.epistola.suite.tenants.Tenant
import app.epistola.suite.testing.BundledCatalogFingerprints
import app.epistola.suite.testing.testCatalog
import app.epistola.suite.testing.withReleaseFingerprint
import app.epistola.suite.testing.withRequiredDataExample
import app.epistola.suite.themes.commands.CreateTheme
import app.epistola.template.model.ThemeRef
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.TestRestTemplate
import org.springframework.core.io.ByteArrayResource
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.util.LinkedMultiValueMap
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * The catalog list mutates through a single always-present `#catalog-list`
 * swap region (regression for the broken table layout: an empty→first-catalog
 * create previously had no swap target and returned a bare `<tbody>` the
 * browser fragment parser relocated). Every list mutation must return that
 * wrapper containing *either* the table *or* the empty state.
 */
class CatalogListHandlerTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var restTemplate: TestRestTemplate

    private fun htmxForm() = HttpHeaders().apply {
        contentType = MediaType.APPLICATION_FORM_URLENCODED
        add("HX-Request", "true")
    }

    /** A plain browser form POST — no HX-Request, i.e. the no-JS fallback path. */
    private fun plainForm() = HttpHeaders().apply {
        contentType = MediaType.APPLICATION_FORM_URLENCODED
    }

    @Test
    fun `HTMX GET new returns the dialog fragment`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog New Dialog") }

        whenever {
            restTemplate.exchange(
                "/tenants/${t.id}/catalogs/new",
                HttpMethod.GET,
                HttpEntity<Void>(HttpHeaders().apply { add("HX-Request", "true") }),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            // The dialog-shell chrome + the caller-owned form with its fields.
            assertThat(body).contains("id=\"create-catalog-dialog\"")
            assertThat(body).contains("id=\"create-catalog-form\"")
            assertThat(body).contains("name=\"name\"")
            assertThat(body).contains("name=\"slug\"")
            // It is a fragment, not the whole page (no app shell).
            assertThat(body).doesNotContain("<html")
        }
    }

    @Test
    fun `HTMX POST create invalid retargets the form with 422`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog Create Invalid") }

        whenever {
            val payload = LinkedMultiValueMap<String, String>()
            payload.add("slug", "BAD SLUG") // uppercase + space → fails asCatalogId
            payload.add("name", "Bad Slug Cat")
            restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/create",
                HttpEntity(payload, htmxForm()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            // Retargets the FORM (not the dialog, not the list) so the open modal
            // dialog is never removed from the top layer.
            assertThat(response.headers.getFirst("HX-Retarget")).isEqualTo("#create-catalog-form")
            assertThat(response.headers.getFirst("HX-Reswap")).isEqualTo("outerHTML")
            val body = response.body!!
            assertThat(body).contains("id=\"create-catalog-form\"")
            assertThat(body).contains("form-error")
        }
    }

    @Test
    fun `HTMX POST create valid goes on to the new catalog's page`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog Create Valid") }

        whenever {
            val payload = LinkedMultiValueMap<String, String>()
            payload.add("slug", "my-catalog")
            payload.add("name", "My Catalog")
            restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/create",
                HttpEntity(payload, htmxForm()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            // On to the new catalog, where its next step (New template) is waiting.
            assertThat(response.headers.getFirst("HX-Location")).isEqualTo("/tenants/${t.id}/catalogs/${t.id}/my-catalog/browse")
            // Persistence verified through the mediator.
            val persisted = withMediator { ListCatalogs(tenantKey = t.id).query() }
            assertThat(persisted.map { it.name }).contains("My Catalog")
        }
    }

    @Test
    fun `HTMX POST create duplicate slug returns 422 with inline error`() = fixture {
        lateinit var t: Tenant
        given {
            t = tenant("Catalog Create Duplicate")
            withMediator {
                CreateCatalog(tenantKey = t.id, id = CatalogKey.of("dup"), name = "Dup Cat").execute()
            }
        }

        whenever {
            val payload = LinkedMultiValueMap<String, String>()
            payload.add("slug", "dup")
            payload.add("name", "Second Dup")
            restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/create",
                HttpEntity(payload, htmxForm()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(response.headers.getFirst("HX-Retarget")).isEqualTo("#create-catalog-form")
            val body = response.body!!
            assertThat(body).contains("A catalog with this ID already exists")
        }
    }

    @Test
    fun `non-HTMX GET new renders the list page with the dialog embedded and open`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog New DirectNav") }

        whenever {
            restTemplate.getForEntity("/tenants/${t.id}/catalogs/new", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            // Full host page (app shell) with the dialog embedded in the mount.
            assertThat(body).contains("<html")
            assertThat(body).contains("id=\"dialog-mount\"")
            assertThat(body).contains("id=\"create-catalog-dialog\"")
        }
    }

    @Test
    fun `HTMX GET register returns the dialog fragment`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog Subscribe Dialog") }

        whenever {
            restTemplate.exchange(
                "/tenants/${t.id}/catalogs/subscribe",
                HttpMethod.GET,
                HttpEntity<Void>(HttpHeaders().apply { add("HX-Request", "true") }),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            // The dialog-shell chrome + the caller-owned form with its fields.
            assertThat(body).contains("id=\"subscribe-catalog-dialog\"")
            assertThat(body).contains("id=\"subscribe-catalog-form\"")
            assertThat(body).contains("name=\"sourceUrl\"")
            assertThat(body).contains("name=\"authType\"")
            // It is a fragment, not the whole page (no app shell).
            assertThat(body).doesNotContain("<html")
        }
    }

    @Test
    fun `HTMX POST register invalid URL shows the form error and keeps the form`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog Subscribe Invalid") }

        whenever {
            val payload = LinkedMultiValueMap<String, String>()
            // A classpath: URL outside the bundled catalogs is refused before anything is fetched.
            payload.add("sourceUrl", "classpath:application.json")
            restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/subscribe",
                HttpEntity(payload, htmxForm()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            // The OOB error slot handles the swap — no retarget, primary swap disabled —
            // so the live form (URL, auth type, credential toggle) is left untouched.
            assertThat(response.headers.getFirst("HX-Reswap")).isEqualTo("none")
            assertThat(response.headers.getFirst("HX-Retarget")).isNull()
            val body = response.body!!
            assertThat(body).contains("id=\"subscribe-catalog-error\"")
            assertThat(body).contains("Failed to register catalog")
            assertThat(body).contains("Only catalogs bundled with Epistola may be read from the classpath")
        }
    }

    @Test
    fun `non-HTMX POST register invalid re-embeds the open dialog with the error inside it`() = fixture {
        // The subscribe form keeps a real no-JS fallback (method="post" th:action), so
        // this branch is reachable. It must put the user back INTO the dialog: dropping
        // them on a bare list loses everything they typed, and the list's own error
        // banner would sit behind the modal backdrop where it cannot be read.
        lateinit var t: Tenant
        given { t = tenant("Catalog Subscribe NoJs") }

        whenever {
            val payload = LinkedMultiValueMap<String, String>()
            payload.add("sourceUrl", "classpath:application.json")
            restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/subscribe",
                HttpEntity(payload, plainForm()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            val body = response.body!!
            // The subscribe dialog is embedded in the mount and opened on load…
            assertThat(body).contains("id=\"subscribe-catalog-dialog\"")
            assertThat(body).contains("id=\"subscribe-catalog-form\"")
            // …and the message renders in the dialog's own form-error slot, which
            // epistola-web/form-error fills from the standardized `error` model key.
            assertThat(body).contains("id=\"subscribe-catalog-error\"")
            assertThat(body).contains("Failed to register catalog")
        }
    }

    @Test
    fun `HTMX POST register valid closes the dialog and OOB-refreshes the list`(@TempDir dir: Path) = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog Subscribe Valid") }

        whenever {
            // A file: source inside the configured file root (java.io.tmpdir in the test profile).
            val manifest = dir.resolve("catalog.json")
            manifest.writeText(
                """
                {
                  "schemaVersion": 8,
                  "catalog": { "key": "epistola-demo", "registry": "exchange.epistola.app", "namespace": "epistola", "name": "Epistola Demo Catalog" },
                  "publisher": { "name": "Test" },
                  "release": { "version": "1.0.0" },
                  "resources": []
                }
                """.trimIndent(),
            )
            // A wire-v8 release names its fingerprint, as its publisher wrote it.
            BundledCatalogFingerprints.sealCatalogDirectory(dir)
            val payload = LinkedMultiValueMap<String, String>()
            payload.add("sourceUrl", manifest.toUri().toString())
            restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/subscribe",
                HttpEntity(payload, htmxForm()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            // Stay-on-list: close the dialog + OOB-refresh the list region (the
            // extra dialogSuccess event drives the app-shell search-box reset).
            assertThat(response.headers.getFirst("HX-Trigger"))
                .isEqualTo("""{"closeDialog": null, "dialogSuccess": null}""")
            assertThat(response.headers.getFirst("HX-Reswap")).isEqualTo("none")
            val body = response.body!!
            assertThat(body).contains("id=\"catalog-list\"")
            assertThat(body).contains("hx-swap-oob")
            assertThat(body).contains("Epistola Demo Catalog")
            // Persistence verified through the mediator.
            val persisted = withMediator { ListCatalogs(tenantKey = t.id).query() }
            assertThat(persisted.map { it.name }).contains("Epistola Demo Catalog")
        }
    }

    @Test
    fun `non-HTMX GET register renders the list page with the dialog embedded and open`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog Subscribe DirectNav") }

        whenever {
            restTemplate.getForEntity("/tenants/${t.id}/catalogs/subscribe", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            // Full host page (app shell) with the dialog embedded in the mount.
            assertThat(body).contains("<html")
            assertThat(body).contains("id=\"dialog-mount\"")
            assertThat(body).contains("id=\"subscribe-catalog-dialog\"")
        }
    }

    @Test
    fun `plain list route does not embed the create dialog`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog Plain List") }

        whenever {
            restTemplate.getForEntity("/tenants/${t.id}/catalogs", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            // The mount is present but empty on the plain list route (openDialog is
            // unset, so the th:if guard must wrap the th:replace). See docs/dialog-forms.md.
            assertThat(body).contains("id=\"dialog-mount\"")
            assertThat(body).doesNotContain("id=\"create-catalog-dialog\"")
        }
    }

    @Test
    fun `the catalogs page leads with New catalog, the other actions in one menu, and labels each row's actions`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog Actions") }

        whenever { restTemplate.getForEntity("/tenants/${t.id}/catalogs", String::class.java) }

        then {
            val body = result<org.springframework.http.ResponseEntity<String>>().body!!
            val header = body.substringBefore("id=\"catalog-list\"")
            val menu = header.substringAfter("id=\"catalog-more-menu\"").substringBefore("data-testid=\"catalog-create-open\"")
            assertThat(menu).contains("data-testid=\"catalog-import-open\"", "data-testid=\"catalog-subscribe-open\"", "data-testid=\"catalog-graph-open\"")
            assertThat(header).containsPattern("class=\"ep-btn ep-btn-primary\"[^>]*data-testid=\"catalog-create-open\"")
            val defaultRow = body.substringAfter("id=\"catalog-list\"").substringAfter("/catalogs/${t.id}/default/browse").substringBefore("</tr>")
            assertThat(defaultRow).contains(">Export</button>", ">Publish…</button>").containsPattern(">\\s*Delete\\s*</button>")
                .`as`("no bare icons left").doesNotContain("ep-btn-icon")
        }
    }

    @Test
    fun `removing a catalog returns the whole #catalog-list region (parser-safe, not a bare tbody)`() = fixture {
        lateinit var t: Tenant
        given {
            t = tenant("Catalog List Remove")
            listOf("keep-cat" to "Keep Cat", "gone-cat" to "Gone Cat").forEach { (slug, name) ->
                val p = LinkedMultiValueMap<String, String>()
                p.add("slug", slug)
                p.add("name", name)
                restTemplate.postForEntity("/tenants/${t.id}/catalogs/create", HttpEntity(p, htmxForm()), String::class.java)
            }
        }

        whenever {
            restTemplate.exchange(
                "/tenants/${t.id}/catalogs/${t.id}/gone-cat/delete",
                HttpMethod.POST,
                HttpEntity<Void>(HttpHeaders().apply { add("HX-Request", "true") }),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            // The unregister response is the full stable region containing a
            // complete <table> (not a bare <tbody> the browser would relocate),
            // with the removed catalog gone and the survivor still listed.
            assertThat(body).contains("id=\"catalog-list\"")
            assertThat(body).contains("<table").contains("</table>")
            assertThat(body).contains("Keep Cat")
            assertThat(body).doesNotContain("Gone Cat")
        }
    }

    @Test
    fun `a drifted AUTHORED catalog shows 'pending changes' in the Version column - a clean one does not`() = fixture {
        lateinit var t: Tenant
        given {
            t = tenant("Catalog List Drift")
            withMediator {
                // Clean: released, untouched.
                val clean = CatalogKey.of("clean-cat")
                CreateCatalog(tenantKey = t.id, id = clean, name = "Clean Cat").execute()
                CreateTheme(id = ThemeId(ThemeKey.of("ct1"), testCatalog(TenantId(t.id), clean)), name = "C1", catalogVersion = null).execute()
                MarkCatalogReady(testCatalog(t.id, clean), catalogVersion = null).execute()
                ReleaseCatalogDraft(testCatalog(t.id, clean), version = "1.0.0", catalogVersion = null).execute()

                // Drifted: released, then edited.
                val drift = CatalogKey.of("drift-cat")
                CreateCatalog(tenantKey = t.id, id = drift, name = "Drift Cat").execute()
                CreateTheme(id = ThemeId(ThemeKey.of("dt1"), testCatalog(TenantId(t.id), drift)), name = "D1", catalogVersion = null).execute()
                MarkCatalogReady(testCatalog(t.id, drift), catalogVersion = null).execute()
                ReleaseCatalogDraft(testCatalog(t.id, drift), version = "2.0.0", catalogVersion = null).execute()
                CreateTheme(id = ThemeId(ThemeKey.of("dt2"), testCatalog(TenantId(t.id), drift)), name = "D2 (post-release)", catalogVersion = null).execute()
            }
        }

        whenever {
            restTemplate.getForEntity("/tenants/${t.id}/catalogs", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            // Drifted catalog: version + the pending-changes hint with the
            // "exports as v2.0.0-dev" title.
            assertThat(body).contains("pending changes")
            assertThat(body).contains("v2.0.0-dev")
            // Clean catalog's row carries no pending hint (only the drifted one).
            assertThat(body.split("pending changes")).hasSize(2) // exactly one occurrence
        }
    }

    @Test
    fun `the system catalog is not offered for export`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog System Export") }

        whenever {
            restTemplate.getForEntity("/tenants/${t.id}/catalogs", String::class.java)
        }

        then {
            val body = result<org.springframework.http.ResponseEntity<String>>().body!!
            // Every installation has it, and what it keeps is not the archive it came in.
            assertThat(body).contains("/tenants/${t.id}/catalogs/${t.id}/default/export-check")
            assertThat(body).doesNotContain("/tenants/${t.id}/catalogs/epistola/system/export-check")
        }
    }

    @Test
    fun `export-check confirms that the working copy is exported as it is`() = fixture {
        lateinit var t: Tenant
        given {
            t = tenant("Export Confirmation Dialog")
            withMediator {
                CreateCatalog(
                    tenantKey = t.id,
                    id = CatalogKey.of("exportable-cat"),
                    name = "Exportable Cat",
                ).execute()
            }
        }

        whenever {
            restTemplate.exchange(
                "/tenants/${t.id}/catalogs/${t.id}/exportable-cat/export-check",
                HttpMethod.GET,
                HttpEntity<Void>(HttpHeaders().apply { add("HX-Request", "true") }),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.headers.getFirst("HX-Redirect")).isNull()
            val body = response.body!!
            assertThat(body).contains("id=\"export-confirmation-dialog\"")
            assertThat(body).contains("The working copy is exported as it is now")
            assertThat(body).contains("action=\"/tenants/${t.id}/catalogs/${t.id}/exportable-cat/export\"")
            assertThat(body).contains("hx-boost=\"false\"")
            assertThat(body).contains("Export as ZIP")
            // Nothing released, so nothing to choose between: no version picker at all.
            assertThat(body).doesNotContain("export-version")
        }
    }

    @Test
    fun `a catalog with a retained release offers it, and exporting it names the version`() = fixture {
        lateinit var t: Tenant
        given {
            t = tenant("Export Released Dialog")
            withMediator {
                val catalogKey = CatalogKey.of("released-cat")
                CreateCatalog(tenantKey = t.id, id = catalogKey, name = "Released Cat").execute()
                CreateTheme(id = ThemeId(ThemeKey.of("brand"), testCatalog(TenantId(t.id), catalogKey)), name = "Brand", catalogVersion = null).execute()
                MarkCatalogReady(testCatalog(t.id, catalogKey), catalogVersion = null).execute()
                ReleaseCatalogDraft(testCatalog(t.id, catalogKey), version = "1.0.0", catalogVersion = null).execute()
            }
        }

        whenever {
            restTemplate.exchange(
                "/tenants/${t.id}/catalogs/${t.id}/released-cat/export-check",
                HttpMethod.GET,
                HttpEntity<Void>(HttpHeaders().apply { add("HX-Request", "true") }),
                String::class.java,
            )
        }

        then {
            val body = result<org.springframework.http.ResponseEntity<String>>().body!!
            assertThat(body).contains("export-version")
            assertThat(body).contains("Release v1.0.0")

            val download = restTemplate.exchange(
                "/tenants/${t.id}/catalogs/${t.id}/released-cat/export?version=1.0.0",
                HttpMethod.GET,
                HttpEntity<Void>(HttpHeaders()),
                ByteArray::class.java,
            )
            assertThat(download.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(download.headers.getFirst("Content-Disposition"))
                .`as`("the filename names the release, not a -dev working copy")
                .contains("released-cat-1.0.0.zip")
        }
    }

    @Test
    fun `HTMX GET import returns the dialog fragment`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog Import Dialog") }

        whenever {
            restTemplate.exchange(
                "/tenants/${t.id}/catalogs/import",
                HttpMethod.GET,
                HttpEntity<Void>(HttpHeaders().apply { add("HX-Request", "true") }),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            // The dialog-shell chrome + the caller-owned multipart form with its fields.
            assertThat(body).contains("id=\"import-catalog-dialog\"")
            assertThat(body).contains("id=\"import-catalog-form\"")
            // An import adds the archive's release as it is; there is nothing to merge or replace.
            assertThat(body).doesNotContain("name=\"authoredMode\"")
            assertThat(body).contains("type=\"file\"")
            // An import receives the release, whatever the catalog: there is no type to choose (ADR 0032).
            assertThat(body).doesNotContain("name=\"catalogType\"").doesNotContain("Subscribed").doesNotContain("Authored")
            assertThat(body).contains("Installs the release in this file beside the catalog&#39;s others. If you have changed the catalog here, merge the release into your next release afterwards.")
            // It is a fragment, not the whole page (no app shell).
            assertThat(body).doesNotContain("<html")
        }
    }

    @Test
    fun `HTMX POST import with no file shows the form error`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog Import No File") }

        whenever {
            // Multipart POST with another part but NO file part.
            val payload = LinkedMultiValueMap<String, Any>()
            payload.add("confirmMigration", "false")
            val headers = HttpHeaders().apply {
                contentType = MediaType.MULTIPART_FORM_DATA
                add("HX-Request", "true")
            }
            restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/import",
                HttpEntity(payload, headers),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            // Shaped global form error (HtmxDsl.globalFormError): the body/file input
            // is NOT re-rendered — only the global error slot is OOB-swapped.
            assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(response.headers.getFirst("HX-Reswap")).isEqualTo("none")
            val body = response.body!!
            assertThat(body).contains("No file provided")
            assertThat(body).contains("id=\"import-catalog-error\"")
        }
    }

    @Test
    fun `non-HTMX GET import renders the list page with the dialog embedded and open`() = fixture {
        lateinit var t: Tenant
        given { t = tenant("Catalog Import DirectNav") }

        whenever {
            restTemplate.getForEntity("/tenants/${t.id}/catalogs/import", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            // Full host page (app shell) with the dialog embedded in the mount.
            assertThat(body).contains("<html")
            assertThat(body).contains("id=\"dialog-mount\"")
            assertThat(body).contains("id=\"import-catalog-dialog\"")
        }
    }

    @Test
    fun `HTMX POST import valid redirects to the imported catalog's browse page`() = fixture {
        lateinit var consumer: Tenant
        lateinit var zipHolder: ByteArray
        given {
            // Export the demo catalog from a publisher tenant to get a real ZIP…
            val publisher = tenant("Catalog Import Publisher")
            withMediator {
                RegisterCatalog(publisher.id, sourceUrl = "classpath:epistola/catalogs/fixture/catalog.json", authType = AuthType.NONE).execute()
                InstallFromCatalog(catalog = testCatalog(publisher.id, CatalogKey.of("epistola-demo"))).execute()
                zipHolder = ExportCatalogZip(catalog = testCatalog(publisher.id, CatalogKey.of("epistola-demo"))).execute().zipBytes
            }
            // …then import it into a fresh consumer tenant via the UI endpoint.
            consumer = tenant("Catalog Import Consumer")
        }

        whenever {
            val payload = LinkedMultiValueMap<String, Any>()
            payload.add(
                "file",
                HttpEntity(
                    object : ByteArrayResource(zipHolder) {
                        override fun getFilename(): String = "demo.zip"
                    },
                    HttpHeaders().apply { contentType = MediaType.parseMediaType("application/zip") },
                ),
            )
            restTemplate.postForEntity(
                "/tenants/${consumer.id}/catalogs/import",
                HttpEntity(
                    payload,
                    HttpHeaders().apply {
                        contentType = MediaType.MULTIPART_FORM_DATA
                        add("HX-Request", "true")
                    },
                ),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            // Success = HX-Redirect to the imported catalog's browse page; the
            // dialog disappears with the navigation.
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.headers.getFirst("HX-Redirect"))
                .isEqualTo("/tenants/${consumer.id}/catalogs/epistola/epistola-demo/browse")
            // A catalog the tenant did not have is created holding the release, and can be changed here.
            val imported = withMediator { GetCatalog(testCatalog(consumer.id, CatalogKey.of("epistola-demo"))).query() }
            assertThat(imported?.latestReleaseVersion).isNotNull()
            assertThat(withMediator { GetCatalogEditability(testCatalog(consumer.id, CatalogKey.of("epistola-demo"))).query().editable }).isTrue()
        }
    }

    @Test
    fun `an import whose release fails to install says so and leaves no catalog behind`() {
        val consumer = createTenant("Catalog Import Broken")
        // An image the renderer would fetch from a URL is refused on every write path.
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="96" height="96"><image href="http://169.254.169.254/latest/meta-data" width="96" height="96"/></svg>"""
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(svg.toByteArray()).joinToString("") { "%02x".format(it) }
        val archive = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                mapOf(
                    "catalog.json" to """{"schemaVersion":8,"catalog":{"registry":"exchange.epistola.app","namespace":"acme","key":"broken","name":"Broken","description":null,"attributes":[],"keywords":[],"presentation":null,"license":null},"publisher":{"name":"Test","url":null},"release":{"version":"1.0.0","releasedAt":null,"fingerprint":null},"compatibility":null,"includes":null,"dependencies":[],"resources":[{"type":"image","key":"mark","name":"Mark","description":null,"updatedAt":null,"detailUrl":"./resources/image/mark.json"}]}""",
                    "resources/image/mark.json" to """{"schemaVersion":8,"resource":{"key":"mark","name":"Mark","mediaType":"image/svg+xml","width":96,"height":96,"contentHash":"$hash","type":"image"}}""",
                    "bin/$hash" to svg,
                ).forEach { (name, body) ->
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(body.toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray().let(::withReleaseFingerprint)
        val payload = LinkedMultiValueMap<String, Any>()
        payload.add(
            "file",
            HttpEntity(
                object : ByteArrayResource(archive) {
                    override fun getFilename(): String = "broken.zip"
                },
                HttpHeaders().apply { contentType = MediaType.parseMediaType("application/zip") },
            ),
        )

        val response = restTemplate.postForEntity(
            "/tenants/${consumer.id}/catalogs/import",
            HttpEntity(
                payload,
                HttpHeaders().apply {
                    contentType = MediaType.MULTIPART_FORM_DATA
                    add("HX-Request", "true")
                },
            ),
            String::class.java,
        )

        assertThat(response.headers.getFirst("HX-Redirect")).`as`("no browse page of a catalog that is not there").isNull()
        assertThat(response.body).contains("could not be installed").contains("image/mark")
        assertThat(withMediator { GetCatalog(testCatalog(consumer.id, CatalogKey.of("broken"))).query() }).isNull()
    }

    @Test
    fun `an archive from before wire v8 is not installed until its registry and namespace are named`() {
        val consumer = createTenant("Catalog Import Pre V8")
        val manifest = """{"schemaVersion":7,"catalog":{"slug":"old-letters","name":"Old letters"},"publisher":{"name":"Test"},"release":{"version":"1.0.0"},"resources":[]}"""
        val archive = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("catalog.json"))
                zip.write(manifest.toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        fun upload(vararg fields: Pair<String, String>): org.springframework.http.ResponseEntity<String> {
            val payload = LinkedMultiValueMap<String, Any>()
            payload.add(
                "file",
                HttpEntity(
                    object : ByteArrayResource(archive) {
                        override fun getFilename(): String = "old.zip"
                    },
                    HttpHeaders().apply { contentType = MediaType.parseMediaType("application/zip") },
                ),
            )
            fields.forEach { (k, v) -> payload.add(k, v) }
            return restTemplate.postForEntity(
                "/tenants/${consumer.id}/catalogs/import",
                HttpEntity(
                    payload,
                    HttpHeaders().apply {
                        contentType = MediaType.MULTIPART_FORM_DATA
                        add("HX-Request", "true")
                    },
                ),
                String::class.java,
            )
        }

        val asked = upload()
        assertThat(asked.headers.getFirst("HX-Redirect")).isNull()
        val prompt = asked.body!!.substringAfter("data-testid=\"import-name-required\"")
        assertThat(prompt).`as`("proposed: what the 2.0 migration named this tenant's own catalogs, local in its namespace")
            .contains("name=\"registry\"", "value=\"local\"", "name=\"namespace\"", "value=\"${app.epistola.suite.catalog.CatalogIdentityProperties.defaultNamespace(consumer.id)}\"")
            .contains("name=\"confirmMigration\" value=\"true\"")
        assertThat(withMediator { GetCatalog(testCatalog(consumer.id, CatalogKey.of("old-letters"))).query() }).`as`("nothing decided silently").isNull()

        val named = upload("registry" to "exchange.epistola.app", "namespace" to "old-letters-ns", "confirmMigration" to "true")
        assertThat(named.headers.getFirst("HX-Redirect")).`as`(named.body).contains("/catalogs/old-letters-ns/old-letters/browse")
        assertThat(withMediator { GetCatalog(testCatalog(consumer.id, CatalogKey.of("old-letters"))).query()!!.namespace }).isEqualTo("old-letters-ns")
    }

    @Test
    fun `an import of a release that renders with newer rendering defaults says to upgrade Epistola`() {
        val consumer = createTenant("Catalog Import Too New Defaults")
        val archive = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("catalog.json"))
                zip.write(
                    """{"schemaVersion":8,"catalog":{"registry":"exchange.epistola.app","namespace":"acme","key":"newer","name":"Newer","description":null,"attributes":[],"keywords":[],"presentation":null,"license":null},"publisher":{"name":"Test","url":null},"release":{"version":"1.0.0","releasedAt":null,"fingerprint":null,"metadata":{"app.epistola.suite":{"renderingDefaultsVersion":99}}},"compatibility":null,"includes":null,"dependencies":[],"resources":[]}""".toByteArray(),
                )
                zip.closeEntry()
            }
        }.toByteArray().let(::withReleaseFingerprint)
        val payload = LinkedMultiValueMap<String, Any>()
        payload.add(
            "file",
            HttpEntity(
                object : ByteArrayResource(archive) {
                    override fun getFilename(): String = "newer.zip"
                },
                HttpHeaders().apply { contentType = MediaType.parseMediaType("application/zip") },
            ),
        )

        val response = restTemplate.postForEntity(
            "/tenants/${consumer.id}/catalogs/import",
            HttpEntity(
                payload,
                HttpHeaders().apply {
                    contentType = MediaType.MULTIPART_FORM_DATA
                    add("HX-Request", "true")
                },
            ),
            String::class.java,
        )

        assertThat(response.headers.getFirst("HX-Redirect")).isNull()
        assertThat(response.body).contains("this release needs a newer Epistola").contains("Upgrade Epistola to receive this release")
        assertThat(withMediator { GetCatalog(testCatalog(consumer.id, CatalogKey.of("newer"))).query() }).isNull()
    }

    @Test
    fun `authored catalog metadata sections can be edited independently from the catalog's Settings page`() = fixture {
        lateinit var t: Tenant
        lateinit var otherCatalogImageSlug: String
        given {
            t = tenant("Catalog Metadata")
            withMediator {
                val catalogKey = CatalogKey.of("metadata")
                CreateCatalog(tenantKey = t.id, id = catalogKey, name = "Before").execute()
                CreateAttributeDefinition(
                    id = AttributeId(AttributeKey.of("audience"), testCatalog(TenantId(t.id), catalogKey)),
                    displayName = "Audience",
                    allowedValues = listOf("municipalities"),
                    catalogVersion = null,
                ).execute()
                UpdateCatalogMetadata(
                    catalog = testCatalog(t.id, catalogKey),
                    name = "Before",
                    description = null,
                    attributes = listOf(AttributeAssignment("metadata", "audience", "municipalities")),
                ).execute()

                // The presentation controls are only offered for a catalog that has an image
                // (.agents/rules/ui-affordances.md). Giving this one its own also sharpens the
                // isolation assertions below: the picker must show this image and not the other
                // catalog's.
                UploadAsset(
                    catalog = testCatalog(t.id, catalogKey),
                    name = "Own catalog image",
                    mediaType = AssetMediaType.SVG,
                    content = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray(),
                    width = null,
                    height = null,
                    catalogVersion = null,
                ).execute()

                val otherCatalogKey = CatalogKey.of("other-images")
                CreateCatalog(tenantKey = t.id, id = otherCatalogKey, name = "Other images").execute()
                otherCatalogImageSlug = UploadAsset(
                    catalog = testCatalog(t.id, otherCatalogKey),
                    name = "Other catalog image",
                    mediaType = AssetMediaType.SVG,
                    content = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray(),
                    width = null,
                    height = null,
                    catalogVersion = null,
                ).execute().id.value
            }
        }

        whenever {
            val browseResponse = restTemplate.getForEntity(
                "/tenants/${t.id}/catalogs/metadata/settings",
                String::class.java,
            )
            assertThat(browseResponse.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(browseResponse.body)
                .contains("id=\"dialog-mount\"")
                .contains("class=\"ep-panel detail-section\"")
                .contains("class=\"catalog-detail-summary\"")
                .contains("class=\"catalog-detail-grid\"")
                .contains("Edit details")
                .contains("hx-target=\"#dialog-mount\"")
                .contains("section=details")
                .contains("section=attributes")
                .contains("section=keywords")
                .contains("section=presentation")
                .contains("section=license")

            val formResponse = restTemplate.exchange(
                "/tenants/${t.id}/catalogs/metadata/metadata?section=details",
                HttpMethod.GET,
                HttpEntity<Void>(HttpHeaders().apply { add("HX-Request", "true") }),
                String::class.java,
            )
            assertThat(formResponse.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(formResponse.body).contains("id=\"catalog-metadata-dialog\"")
            assertThat(formResponse.body).doesNotContain("class=\"ep-dialog ep-dialog-lg\" open")
            assertThat(formResponse.body).contains("name=\"name\"").doesNotContain("name=\"keywords\"")
            assertThat(formResponse.body).contains("hx-target=\"#dialog-mount\"")

            val details = LinkedMultiValueMap<String, String>()
            details.add("section", "details")
            details.add("name", "Discoverable catalog")
            details.add("description", "Metadata shown to catalog consumers")
            val detailsResponse = restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/metadata/metadata",
                HttpEntity(details, htmxForm()),
                String::class.java,
            )
            assertThat(detailsResponse.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(detailsResponse.headers.getFirst("HX-Redirect")).isNotNull()

            val attributesFormResponse = restTemplate.exchange(
                "/tenants/${t.id}/catalogs/metadata/metadata?section=attributes",
                HttpMethod.GET,
                HttpEntity<Void>(HttpHeaders().apply { add("HX-Request", "true") }),
                String::class.java,
            )
            assertThat(attributesFormResponse.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(attributesFormResponse.body)
                .contains("name=\"attribute_system.locale\"")
                .doesNotContain("attribute_metadata.audience")

            val unsupportedAttribute = LinkedMultiValueMap<String, String>()
            unsupportedAttribute.add("section", "attributes")
            unsupportedAttribute.add("attribute_metadata.audience", "municipalities")
            val unsupportedAttributeResponse = restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/metadata/metadata",
                HttpEntity(unsupportedAttribute, htmxForm()),
                String::class.java,
            )
            assertThat(unsupportedAttributeResponse.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            // Shaped for HTMX (it swaps an error status only with HX-Reswap): into the dialog's error slot.
            assertThat(unsupportedAttributeResponse.headers.getFirst("HX-Reswap")).isEqualTo("none")
            assertThat(unsupportedAttributeResponse.body).contains("id=\"catalog-metadata-error\"").contains("Only the locale discovery attribute can be changed")

            val locale = LinkedMultiValueMap<String, String>()
            locale.add("section", "attributes")
            locale.add("attribute_system.locale", "nl-NL")
            val localeResponse = restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/metadata/metadata",
                HttpEntity(locale, htmxForm()),
                String::class.java,
            )
            assertThat(localeResponse.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(localeResponse.headers.getFirst("HX-Redirect")).isNotNull()

            val duplicateKeywords = LinkedMultiValueMap<String, String>()
            duplicateKeywords.add("section", "keywords")
            duplicateKeywords.add("keywords", "Letters\nLetters")
            val invalidKeywordsResponse = restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/metadata/metadata",
                HttpEntity(duplicateKeywords, htmxForm()),
                String::class.java,
            )
            assertThat(invalidKeywordsResponse.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(invalidKeywordsResponse.body)
                .contains("Keywords must be unique")
                .contains("id=\"catalog-metadata-error\"")

            val keywords = LinkedMultiValueMap<String, String>()
            keywords.add("section", "keywords")
            keywords.add("keywords", "Letters\nDutch")
            val keywordsResponse = restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/metadata/metadata",
                HttpEntity(keywords, htmxForm()),
                String::class.java,
            )
            assertThat(keywordsResponse.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(keywordsResponse.headers.getFirst("HX-Redirect")).isNotNull()

            val presentationFormResponse = restTemplate.exchange(
                "/tenants/${t.id}/catalogs/metadata/metadata?section=presentation",
                HttpMethod.GET,
                HttpEntity<Void>(HttpHeaders().apply { add("HX-Request", "true") }),
                String::class.java,
            )
            assertThat(presentationFormResponse.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(presentationFormResponse.body).contains("Own catalog image")
            assertThat(presentationFormResponse.body).doesNotContain("Other catalog image")

            val crossCatalogPresentation = LinkedMultiValueMap<String, String>()
            crossCatalogPresentation.add("section", "presentation")
            crossCatalogPresentation.add("iconAssetSlug", otherCatalogImageSlug)
            val crossCatalogPresentationResponse = restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/metadata/metadata",
                HttpEntity(crossCatalogPresentation, htmxForm()),
                String::class.java,
            )
            assertThat(crossCatalogPresentationResponse.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(crossCatalogPresentationResponse.body)
                .contains("Presentation assets must be installed images from this catalog")

            val invalidLicense = LinkedMultiValueMap<String, String>()
            invalidLicense.add("section", "license")
            invalidLicense.add("licenseName", "Invalid")
            invalidLicense.add("licenseSpdx", "MIT OR")
            val invalidLicenseResponse = restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/metadata/metadata",
                HttpEntity(invalidLicense, htmxForm()),
                String::class.java,
            )
            assertThat(invalidLicenseResponse.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(invalidLicenseResponse.body).contains("SPDX expression has invalid syntax")

            val license = LinkedMultiValueMap<String, String>()
            license.add("section", "license")
            license.add("licenseName", "Creative Commons Attribution 4.0")
            license.add("licenseSpdx", "CC-BY-4.0")
            license.add("licenseUrl", "https://creativecommons.org/licenses/by/4.0/")
            restTemplate.postForEntity(
                "/tenants/${t.id}/catalogs/metadata/metadata",
                HttpEntity(license, htmxForm()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            // Details go out with a version, so editing them goes back to the next version's page.
            assertThat(response.headers.getFirst("HX-Redirect"))
                .isEqualTo("/tenants/${t.id}/catalogs/${t.id}/metadata/draft")

            val catalog = withMediator { GetCatalog(testCatalog(t.id, CatalogKey.of("metadata"))).query() }!!
            assertThat(catalog.name).isEqualTo("Discoverable catalog")
            assertThat(catalog.catalogMetadata.attributes)
                .containsExactlyInAnyOrder(
                    AttributeAssignment("metadata", "audience", "municipalities"),
                    AttributeAssignment("system", "locale", "nl-NL"),
                )
            assertThat(catalog.catalogMetadata.keywords).containsExactlyInAnyOrder("Letters", "Dutch")
            assertThat(catalog.catalogMetadata.license?.spdxExpression).isEqualTo("CC-BY-4.0")
        }
    }
}
