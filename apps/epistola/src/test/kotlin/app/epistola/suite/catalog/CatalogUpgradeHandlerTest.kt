// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.catalog

import app.epistola.suite.BaseIntegrationTest
import app.epistola.suite.catalog.commands.CreateCatalog
import app.epistola.suite.catalog.commands.ExportCatalogZip
import app.epistola.suite.catalog.commands.ImportCatalogZip
import app.epistola.suite.catalog.commands.InstallFromCatalog
import app.epistola.suite.catalog.commands.RegisterCatalog
import app.epistola.suite.catalog.releases.ReleaseChannel
import app.epistola.suite.catalog.releases.ReleaseProvenance
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.tenants.Tenant
import app.epistola.suite.testing.BundledCatalogFingerprints
import app.epistola.suite.testing.TEST_TENANT_ROLES_HEADER
import app.epistola.suite.testing.TestHttpClient
import app.epistola.suite.testing.testCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ByteArrayResource
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.util.LinkedMultiValueMap
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

private const val EMPTY_MODEL = """{ "modelVersion": 1, "root": "n-root", "themeRef": { "type": "inherit" },
  "nodes": { "n-root": { "id": "n-root", "type": "root", "slots": ["s-root"] } },
  "slots": { "s-root": { "id": "s-root", "nodeId": "n-root", "name": "children", "children": [] } } }"""

private const val DEMO_CATALOG_URL = "classpath:epistola/catalogs/fixture/catalog.json"

/**
 * Handler-level coverage for the subscriber upgrade endpoints (preferred over a
 * browser test per the deterministic-only UI-test philosophy): the preview
 * dialog renders, a no-change apply returns the done fragment, and a
 * cross-catalog conflict is surfaced in the dialog before Apply.
 */
class CatalogUpgradeHandlerTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var restTemplate: TestHttpClient

    private fun htmxGet() = HttpHeaders().apply { add("HX-Request", "true") }

    private fun htmxForm() = HttpHeaders().apply {
        contentType = MediaType.APPLICATION_FORM_URLENCODED
        add("HX-Request", "true")
    }

    @Test
    fun `upgrade-preview renders the no-change dialog for a freshly registered catalog`() = fixture {
        lateinit var testTenant: Tenant
        given {
            testTenant = tenant("Upgrade Preview Tenant")
            withMediator {
                RegisterCatalog(tenantKey = testTenant.id, sourceUrl = DEMO_CATALOG_URL, authType = AuthType.NONE).execute()
                InstallFromCatalog(catalog = testCatalog(testTenant.id, CatalogKey.of("epistola-demo"))).execute()
            }
        }

        whenever {
            restTemplate.exchange(
                "/tenants/${testTenant.id}/catalogs/epistola-demo/upgrade-preview",
                org.springframework.http.HttpMethod.GET,
                HttpEntity<Void>(htmxGet()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("upgrade-dialog")
            assertThat(response.body).contains("Available releases")
            assertThat(response.body).contains("data-testid=\"catalog-available-none\"")
        }
    }

    /**
     * The upgrade preview must name what is new, what is updated and what is removed, before Apply.
     *
     * All three now arrive together — an upgrade reconciles the whole manifest (#850) — which is
     * exactly why naming them matters: the dialog is the last point at which someone can see that a
     * resource they rely on is about to disappear, or that content they have never reviewed is
     * about to be installed. Additions used to be an opt-in checkbox list; the choice went, the
     * visibility must not.
     */
    @Test
    fun `upgrade-preview lists the release the source offers, naming what it adds, changes and removes`(@TempDir tmp: Path) = fixture {
        lateinit var testTenant: Tenant
        given {
            writeDiffCatalog(tmp, version = "1.0.0", templateSlug = "old-letter", themeSize = "11pt")
            val sourceUrl = tmp.resolve("catalog.json").toUri().toString()

            testTenant = tenant("Upgrade Diff Tenant")
            withMediator {
                RegisterCatalog(tenantKey = testTenant.id, sourceUrl = sourceUrl, authType = AuthType.NONE).execute()
                InstallFromCatalog(catalog = testCatalog(testTenant.id, CatalogKey.of("diff-test"))).execute()
            }

            // Move the source on: the template is published under a new slug (so the installed one
            // is REMOVED and the new one is ADDED) and the theme's content changes (CHANGED).
            writeDiffCatalog(tmp, version = "1.1.0", templateSlug = "new-letter", themeSize = "12pt")
        }

        whenever {
            restTemplate.exchange(
                "/tenants/${testTenant.id}/catalogs/diff-test/upgrade-preview",
                org.springframework.http.HttpMethod.GET,
                HttpEntity<Void>(htmxGet()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            val release = body.substringAfter("data-version=\"1.1.0\"")
            assertThat(release).contains("Install").contains("Against v1.0.0")
            // Named, not merely counted, for each of the three kinds.
            assertThat(release).contains("Letter added").contains("Letter removed").contains("House modified")
        }
    }

    /**
     * Installing another release of a catalog the tenant has is releasing (EPIS-2026-011): an
     * administrator and author without the publisher role is shown the releases and told why there
     * is no Install button, and a forged install is refused with that sentence, not an exception.
     */
    @Test
    fun `without the publisher role the releases are listed with no Install, and installing one is refused in words`(@TempDir tmp: Path) = fixture {
        lateinit var testTenant: Tenant
        given {
            writeDiffCatalog(tmp, version = "1.0.0", templateSlug = "old-letter", themeSize = "11pt")
            testTenant = tenant("Upgrade Without Publisher")
            withMediator {
                RegisterCatalog(tenantKey = testTenant.id, sourceUrl = tmp.resolve("catalog.json").toUri().toString(), authType = AuthType.NONE).execute()
                InstallFromCatalog(catalog = testCatalog(testTenant.id, CatalogKey.of("diff-test"))).execute()
            }
            writeDiffCatalog(tmp, version = "1.1.0", templateSlug = "new-letter", themeSize = "12pt")
        }
        val roles = "CONTENT_VIEWER,CONTENT_AUTHOR,TENANT_ADMINISTRATOR"

        whenever {
            val preview = restTemplate.exchange(
                "/tenants/${testTenant.id}/catalogs/diff-test/upgrade-preview",
                org.springframework.http.HttpMethod.GET,
                HttpEntity<Void>(htmxGet().apply { set(TEST_TENANT_ROLES_HEADER, roles) }),
                String::class.java,
            )
            val install = restTemplate.postForEntity(
                "/tenants/${testTenant.id}/catalogs/diff-test/upgrade",
                HttpEntity(LinkedMultiValueMap<String, String>().apply { add("releaseVersion", "1.1.0") }, htmxForm().apply { set(TEST_TENANT_ROLES_HEADER, roles) }),
                String::class.java,
            )
            preview to install
        }

        then {
            val (preview, install) = result<Pair<org.springframework.http.ResponseEntity<String>, org.springframework.http.ResponseEntity<String>>>()
            assertThat(preview.body).contains("data-version=\"1.1.0\"", "data-testid=\"catalog-available-publisher-needed\"", "needs the publisher role")
                .doesNotContain("data-testid=\"catalog-available-install\"")
            assertThat(install.body).contains("needs the publisher role").doesNotContain("does not have permission")
            assertThat(withMediator { app.epistola.suite.catalog.queries.ListCatalogReleaseSummaries(testCatalog(testTenant.id, CatalogKey.of("diff-test"))).query().map { it.version } })
                .containsExactly("1.0.0")
        }
    }

    /** A two-resource catalog whose template slug and theme content are both caller-controlled. */
    private fun writeDiffCatalog(dir: Path, version: String, templateSlug: String, themeSize: String) {
        dir.resolve("resources/themes").createDirectories()
        dir.resolve("resources/templates").createDirectories()

        dir.resolve("catalog.json").writeText(
            """
            {
              "schemaVersion": 8,
              "catalog": { "key": "diff-test", "registry": "exchange.epistola.app", "namespace": "tests", "name": "Diff Test Catalog" },
              "publisher": { "name": "Test" },
              "release": { "version": "$version" },
              "resources": [
                { "type": "theme", "key": "house", "name": "House", "detailUrl": "./resources/themes/house.json" },
                { "type": "template", "key": "$templateSlug", "name": "Letter", "detailUrl": "./resources/templates/$templateSlug.json" }
              ]
            }
            """.trimIndent(),
        )
        dir.resolve("resources/themes/house.json").writeText(
            """
            {
              "schemaVersion": 8,
              "resource": {
                "type": "theme",
                "key": "house",
                "name": "House",
                "documentStyles": { "fontSize": "$themeSize" }
              }
            }
            """.trimIndent(),
        )
        dir.resolve("resources/templates/$templateSlug.json").writeText(
            """
            {
              "schemaVersion": 8,
              "resource": {
                "type": "template",
                "key": "$templateSlug",
                "name": "Letter",
                "dataExamples": [ { "key": "example-1", "name": "Example 1", "data": {} } ],
                "templateModel": $EMPTY_MODEL,
                "variants": [ { "key": "default", "name": "Default", "attributes": {}, "isDefault": true, "templateModel": $EMPTY_MODEL } ]
              }
            }
            """.trimIndent(),
        )
        // A wire-v8 release names its fingerprint, as its publisher wrote it.
        BundledCatalogFingerprints.sealCatalogDirectory(dir)
    }

    @Test
    fun `installing the release already here returns the done fragment and no error`() = fixture {
        lateinit var testTenant: Tenant
        given {
            testTenant = tenant("Upgrade Apply Tenant")
            withMediator {
                RegisterCatalog(tenantKey = testTenant.id, sourceUrl = DEMO_CATALOG_URL, authType = AuthType.NONE).execute()
                InstallFromCatalog(catalog = testCatalog(testTenant.id, CatalogKey.of("epistola-demo"))).execute()
            }
        }

        whenever {
            restTemplate.postForEntity(
                "/tenants/${testTenant.id}/catalogs/epistola-demo/upgrade",
                HttpEntity(
                    org.springframework.util.LinkedMultiValueMap<String, String>().apply {
                        add("releaseVersion", withMediator { app.epistola.suite.catalog.queries.ListCatalogReleaseSummaries(testCatalog(testTenant.id, CatalogKey.of("epistola-demo"))).query().single().version })
                    },
                    htmxForm(),
                ),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).doesNotContain("alert alert-danger")
        }
    }

    /**
     * Error path: previewing an AUTHORED catalog (no source URL) must not 500 —
     * the handler catches and re-renders the dialog with an error alert so the
     * user sees what went wrong. (Conflict-surfacing itself is covered
     * deterministically at the query level in `PreviewCatalogUpgradeTest`.)
     */
    @Test
    fun `upgrade-preview of a non-subscribed catalog re-renders the dialog with an error`() = fixture {
        lateinit var testTenant: Tenant
        given {
            testTenant = tenant("Upgrade Error Tenant")
            withMediator {
                CreateCatalog(tenantKey = testTenant.id, id = CatalogKey.of("authored-cat"), name = "Authored").execute()
            }
        }

        whenever {
            restTemplate.exchange(
                "/tenants/${testTenant.id}/catalogs/authored-cat/upgrade-preview",
                org.springframework.http.HttpMethod.GET,
                HttpEntity<Void>(htmxGet()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("upgrade-dialog")
            // The error renders in the form's global error slot (epistola-web/form-error).
            assertThat(response.body).contains("upgrade-catalog-error")
            assertThat(response.body).contains("form-global-error")
            // No diff → no Apply button rendered.
            assertThat(response.body).doesNotContain("catalog-available-install")
        }
    }

    @Test
    fun `the catalog list shows an explicit check-for-updates control and does not auto-poll`() = fixture {
        lateinit var testTenant: Tenant
        given {
            testTenant = tenant("Upgrade List Explicit")
            withMediator {
                RegisterCatalog(testTenant.id, sourceUrl = DEMO_CATALOG_URL, authType = AuthType.NONE).execute()
            }
        }

        whenever {
            restTemplate.getForEntity("/tenants/${testTenant.id}/catalogs", String::class.java)
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            // Explicit, user-driven: a "Check for updates" button is rendered
            // for the subscribed catalog and the indicator never auto-polls
            // the source on page load.
            assertThat(body).contains("Check for updates")
            assertThat(body).doesNotContain("hx-trigger=\"load\"")
        }
    }

    @Test
    fun `upgrade-check reports UP_TO_DATE for a freshly registered + installed catalog`() = fixture {
        lateinit var testTenant: Tenant
        given {
            testTenant = tenant("Upgrade Check Current")
            withMediator {
                RegisterCatalog(testTenant.id, sourceUrl = DEMO_CATALOG_URL, authType = AuthType.NONE).execute()
                InstallFromCatalog(catalog = testCatalog(testTenant.id, CatalogKey.of("epistola-demo"))).execute()
            }
        }

        whenever {
            restTemplate.exchange(
                "/tenants/${testTenant.id}/catalogs/epistola-demo/upgrade-check",
                org.springframework.http.HttpMethod.GET,
                HttpEntity<Void>(htmxGet()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).`as`("said in words, not only as a tooltip").contains("· up to date<")
            assertThat(response.body).doesNotContain("catalog-upgrade-review")
        }
    }

    @Test
    fun `upgrade-check renders the review button when an update is available`() = fixture {
        lateinit var testTenant: Tenant
        given {
            testTenant = tenant("Upgrade Check Available")
            // Register + install from a file-based source, then advance the
            // source's release so the next check reports UPDATE_AVAILABLE.
            val dir = Files.createTempDirectory("update-catalog")
            val manifest = dir.resolve("catalog.json")
            Files.writeString(
                manifest,
                """{"schemaVersion":$CATALOG_SCHEMA_VERSION,"catalog":{"key":"moving-source","registry":"exchange.epistola.app","namespace":"tests","name":"Moving Source"},""" +
                    """"publisher":{"name":"P"},"release":{"version":"1.0.0"},"resources":[]}""",
            )
            BundledCatalogFingerprints.sealCatalogDirectory(dir)
            withMediator {
                RegisterCatalog(testTenant.id, sourceUrl = manifest.toUri().toString(), authType = AuthType.NONE).execute()
                InstallFromCatalog(catalog = testCatalog(testTenant.id, CatalogKey.of("moving-source"))).execute()
            }
            Files.writeString(
                manifest,
                """{"schemaVersion":$CATALOG_SCHEMA_VERSION,"catalog":{"key":"moving-source","registry":"exchange.epistola.app","namespace":"tests","name":"Moving Source"},""" +
                    """"publisher":{"name":"P"},"release":{"version":"1.1.0"},"resources":[]}""",
            )
            BundledCatalogFingerprints.sealCatalogDirectory(dir)
        }

        whenever {
            restTemplate.exchange(
                "/tenants/${testTenant.id}/catalogs/moving-source/upgrade-check",
                org.springframework.http.HttpMethod.GET,
                HttpEntity<Void>(htmxGet()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            val body = response.body!!
            // The review entry: icon + target version inside the button, full
            // context in the tooltip, gentle pulse via ep-breathe.
            assertThat(body).contains("catalog-upgrade-review")
            assertThat(body).contains("upgrade-preview")
            assertThat(body).contains("Update available — v1.1.0")
            assertThat(body).contains("icon-circle-arrow-up")
            assertThat(body).contains("ep-breathe")
        }
    }

    @Test
    fun `upgrade-check reports source-ahead when the source schema is newer than this Epistola`() = fixture {
        lateinit var testTenant: Tenant
        given {
            testTenant = tenant("Upgrade Check Source Ahead")
            // Register while the source is at the current schema, then advance the
            // source past what this Epistola understands. On the next check,
            // fetchMigratedManifest throws CatalogSchemaTooNewException, which the
            // handler must map to the "upgrade Epistola" state rather than a
            // generic check failure. (Registration eagerly migrates, so a too-new
            // source could never be registered in the first place — the state is
            // only reachable when a live source moves ahead after subscription.)
            val dir = Files.createTempDirectory("ahead-catalog")
            val manifest = dir.resolve("catalog.json")
            Files.writeString(
                manifest,
                """{"schemaVersion":$CATALOG_SCHEMA_VERSION,"catalog":{"key":"new-source","registry":"exchange.epistola.app","namespace":"tests","name":"New Source"},""" +
                    """"publisher":{"name":"P"},"release":{"version":"1.0.0"},"resources":[]}""",
            )
            withMediator {
                RegisterCatalog(testTenant.id, sourceUrl = manifest.toUri().toString(), authType = AuthType.NONE).execute()
            }
            // Source advances to a wire schema newer than this instance supports.
            Files.writeString(
                manifest,
                """{"schemaVersion":99,"catalog":{"key":"new-source","registry":"exchange.epistola.app","namespace":"tests","name":"New Source"},""" +
                    """"publisher":{"name":"P"},"release":{"version":"2.0.0"},"resources":[]}""",
            )
        }

        whenever {
            restTemplate.exchange(
                "/tenants/${testTenant.id}/catalogs/new-source/upgrade-check",
                org.springframework.http.HttpMethod.GET,
                HttpEntity<Void>(htmxGet()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("upgrade Epistola")
            assertThat(response.body).doesNotContain("check failed")
        }
    }

    @Test
    fun `upgrade-check says a catalog imported from a ZIP has no source to ask`() = fixture {
        lateinit var consumer: Tenant
        given {
            // Produce a valid catalog ZIP from the demo…
            val publisher = tenant("Zip Mirror Publisher")
            lateinit var zip: ByteArray
            withMediator {
                RegisterCatalog(publisher.id, sourceUrl = DEMO_CATALOG_URL, authType = AuthType.NONE).execute()
                InstallFromCatalog(catalog = testCatalog(publisher.id, CatalogKey.of("epistola-demo"))).execute()
                zip = ExportCatalogZip(catalog = testCatalog(publisher.id, CatalogKey.of("epistola-demo"))).execute().zipBytes
            }
            // …then import it into a fresh tenant → a received catalog with no source URL.
            consumer = tenant("Zip Mirror Consumer")
            withMediator {
                ImportCatalogZip(tenantKey = consumer.id, zipBytes = zip, provenance = ReleaseProvenance(ReleaseChannel.UPLOAD)).execute()
            }
        }

        whenever {
            restTemplate.exchange(
                "/tenants/${consumer.id}/catalogs/epistola-demo/upgrade-check",
                org.springframework.http.HttpMethod.GET,
                HttpEntity<Void>(htmxGet()),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("No source to ask for newer releases").contains("· ZIP")
        }
    }

    @Test
    fun `importing without a file reports a shaped global form error`() = fixture {
        lateinit var testTenant: Tenant
        given { testTenant = tenant("Import No File") }

        whenever {
            val payload = LinkedMultiValueMap<String, Any>()
            val headers = HttpHeaders().apply {
                contentType = MediaType.MULTIPART_FORM_DATA
                add("HX-Request", "true")
            }
            restTemplate.postForEntity(
                "/tenants/${testTenant.id}/catalogs/import",
                HttpEntity(payload, headers),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            // Shaped error contract (HtmxDsl.globalFormError): real error status +
            // HX-Reswap (the client opt-in marker) + an OOB fragment replacing
            // the form's global error slot.
            assertThat(response.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(response.headers.getFirst("HX-Reswap")).isEqualTo("none")
            assertThat(response.body).contains("import-catalog-error")
            assertThat(response.body).contains("No file provided")
            // The structured import result area is OOB-reset in the same response:
            // the shaped response's primary swap is `none`, so a stale conflict
            // report / migration prompt in #import-error would otherwise linger
            // next to the new message.
            assertThat(response.body).contains("id=\"import-error\"")
        }
    }

    @Test
    fun `importing a too-old ZIP renders the inline schema-error fragment, not a server error`() = fixture {
        lateinit var testTenant: Tenant
        given { testTenant = tenant("Import Too Old") }

        whenever {
            // A minimal catalog ZIP at an older schema version → blocked by the import gate.
            val baos = ByteArrayOutputStream()
            ZipOutputStream(baos).use { zip ->
                zip.putNextEntry(ZipEntry("catalog.json"))
                zip.write(
                    (
                        """{"schemaVersion":2,"catalog":{"slug":"old-zip","name":"Old Zip"},""" +
                            """"publisher":{"name":"P"},"release":{"version":"1.0.0"},"resources":[]}"""
                        ).toByteArray(),
                )
                zip.closeEntry()
            }
            val payload = LinkedMultiValueMap<String, Any>()
            payload.add(
                "file",
                HttpEntity(
                    object : ByteArrayResource(baos.toByteArray()) {
                        override fun getFilename(): String = "old.zip"
                    },
                    HttpHeaders().apply { contentType = MediaType.parseMediaType("application/zip") },
                ),
            )
            restTemplate.postForEntity(
                "/tenants/${testTenant.id}/catalogs/import",
                HttpEntity(
                    payload,
                    HttpHeaders().apply {
                        contentType = MediaType.MULTIPART_FORM_DATA
                        set("HX-Request", "true")
                    },
                ),
                String::class.java,
            )
        }

        then {
            val response = result<org.springframework.http.ResponseEntity<String>>()
            // The blocked import must render the inline schema-error fragment (HTTP
            // 200, actionable message) — NOT crash with a TemplateInputException 500.
            assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
            assertThat(response.body).contains("Import blocked")
            assertThat(response.body).contains("too old")
        }
    }
}
