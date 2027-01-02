// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import app.epistola.suite.catalog.CatalogReadOnlyException
import app.epistola.suite.common.ids.CatalogKey
import app.epistola.suite.htmx.UiLocaleResolver
import app.epistola.suite.i18n.EpistolaMessageSource
import app.epistola.suite.i18n.ErrorTexts
import app.epistola.suite.i18n.Translator
import app.epistola.suite.i18n.UiLocaleProperties
import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.ValidationException
import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import tools.jackson.databind.json.JsonMapper
import java.sql.BatchUpdateException
import java.sql.SQLException

@Tag("unit")
class UiExceptionFilterTest {
    private val objectMapper = JsonMapper.builder().build()
    private val uiLocales = UiLocaleProperties()
    private val translator = Translator(EpistolaMessageSource(uiLocales), uiLocales)
    private val filter = UiExceptionFilter(objectMapper, translator, ErrorTexts(translator), UiLocaleResolver(uiLocales))

    private fun runWith(accept: String?, isHtmx: Boolean, ex: Exception, acceptLanguage: String? = null): MockHttpServletResponse {
        val request = MockHttpServletRequest("POST", "/tenants/t/themes")
        if (acceptLanguage != null) request.addHeader("Accept-Language", acceptLanguage)
        if (accept != null) request.addHeader("Accept", accept)
        if (isHtmx) request.addHeader("HX-Request", "true")
        val response = MockHttpServletResponse()
        filter.doFilter(request, response, FilterChain { _, _ -> throw ex })
        return response
    }

    @Test
    fun `application json Accept returns an RFC 9457 problem body`() {
        val response = runWith(
            MediaType.APPLICATION_JSON_VALUE,
            isHtmx = false,
            CatalogReadOnlyException(CatalogKey("system")),
        )

        assertThat(response.status).isEqualTo(403)
        assertThat(response.contentType).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE)
        val parsed = objectMapper.readTree(response.contentAsString)
        assertThat(parsed.get("type").asString()).isEqualTo("https://epistola.app/errors/catalog-read-only")
        assertThat(parsed.get("status").asInt()).isEqualTo(403)
        assertThat(parsed.get("detail").asString())
            .isEqualTo("Catalog 'system' cannot be changed here.")
        assertThat(parsed.has("code")).isFalse()
    }

    @Test
    fun `application problem+json Accept returns an RFC 9457 problem body`() {
        val response = runWith(
            MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            isHtmx = false,
            CatalogReadOnlyException(CatalogKey("system")),
        )

        assertThat(response.status).isEqualTo(403)
        assertThat(response.contentType).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE)
        val parsed = objectMapper.readTree(response.contentAsString)
        assertThat(parsed.get("type").asString()).isEqualTo("https://epistola.app/errors/catalog-read-only")
    }

    @Test
    fun `HTMX request returns a problem body too`() {
        val response = runWith(accept = null, isHtmx = true, CatalogReadOnlyException(CatalogKey("system")))

        assertThat(response.status).isEqualTo(403)
        assertThat(response.contentType).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE)
        val parsed = objectMapper.readTree(response.contentAsString)
        assertThat(parsed.get("type").asString()).isEqualTo("https://epistola.app/errors/catalog-read-only")
    }

    @Test
    fun `unknown exceptions stay opaque with the internal-error type`() {
        val response = runWith(
            MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            isHtmx = false,
            IllegalStateException("internal boom"),
        )

        assertThat(response.status).isEqualTo(500)
        assertThat(response.contentType).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE)
        val parsed = objectMapper.readTree(response.contentAsString)
        assertThat(parsed.get("type").asString()).isEqualTo("https://epistola.app/errors/internal-error")
        assertThat(parsed.get("detail").asString()).isEqualTo("An unexpected error occurred.")
        assertThat(parsed.get("detail").asString()).doesNotContain("boom")
    }

    @Test
    fun `string truncation (SQLSTATE 22001) maps to a 400, not the opaque 500`() {
        // Safety net for #608: an over-length value that slips past validation hits a
        // VARCHAR(n) column. The fixture mirrors the real batch-insert failure chain —
        // JDBI's UnableToExecuteStatementException (a plain RuntimeException) wrapping
        // pgjdbc's BatchUpdateException wrapping the driver-level SQLException, with the
        // SQLSTATE on both SQL layers, as pgjdbc sets it. 22001 carries no column info,
        // so the message stays form-level rather than a field error.
        val truncation = RuntimeException(
            "Unable to execute statement",
            BatchUpdateException(
                "Batch entry 0 INSERT INTO release_resources ... was aborted",
                "22001",
                intArrayOf(),
                SQLException("ERROR: value too long for type character varying(64)", "22001"),
            ),
        )
        val response = runWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE, isHtmx = false, truncation)

        assertThat(response.status).isEqualTo(400)
        assertThat(response.contentType).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE)
        val parsed = objectMapper.readTree(response.contentAsString)
        assertThat(parsed.get("type").asString()).isEqualTo("https://epistola.app/errors/bad-request")
        assertThat(parsed.get("detail").asString()).contains("too long")
    }

    @Test
    fun `a NUL character (SQLSTATE 22021) maps to a 400, not the opaque 500`() {
        val nul = RuntimeException(
            "Unable to execute statement",
            SQLException("ERROR: invalid byte sequence for encoding \"UTF8\": 0x00", "22021"),
        )
        val response = runWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE, isHtmx = false, nul)

        assertThat(response.status).isEqualTo(400)
        val parsed = objectMapper.readTree(response.contentAsString)
        assertThat(parsed.get("type").asString()).isEqualTo("https://epistola.app/errors/bad-request")
        assertThat(parsed.get("detail").asString()).contains("cannot be stored")
    }

    @Test
    fun `a NUL character in JSON (SQLSTATE 22P05) maps to a 400, not the opaque 500`() {
        // What pgjdbc raises when `\\u0000` reaches a jsonb column, with the data it was in.
        val nul = RuntimeException(
            "Unable to execute statement",
            SQLException("ERROR: unsupported Unicode escape sequence\n  Detail: \\u0000 cannot be converted to text.\n  Where: JSON data, line 1: {\"name\":...", "22P05"),
        )
        val response = runWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE, isHtmx = false, nul)

        assertThat(response.status).isEqualTo(400)
        val parsed = objectMapper.readTree(response.contentAsString)
        assertThat(parsed.get("type").asString()).isEqualTo("https://epistola.app/errors/bad-request")
        assertThat(parsed.get("detail").asString()).contains("cannot be stored")
    }

    @Test
    fun `wantsProblemDetail is true for JSON or HTMX, false for HTML navigations`() {
        fun req(accept: String?, htmx: Boolean = false) = MockHttpServletRequest().apply {
            if (accept != null) addHeader("Accept", accept)
            if (htmx) addHeader("HX-Request", "true")
        }
        assertThat(wantsProblemDetail(req(MediaType.APPLICATION_JSON_VALUE))).isTrue()
        assertThat(wantsProblemDetail(req(MediaType.APPLICATION_PROBLEM_JSON_VALUE))).isTrue()
        assertThat(wantsProblemDetail(req(accept = null, htmx = true))).isTrue()
        assertThat(wantsProblemDetail(req("text/html"))).isFalse()
        assertThat(wantsProblemDetail(req(accept = null))).isFalse()
    }

    @Test
    fun `HTML navigations use container sendError, not a JSON body`() {
        val response = runWith(accept = "text/html", isHtmx = false, CatalogReadOnlyException(CatalogKey("system")))

        assertThat(response.status).isEqualTo(403)
        assertThat(response.errorMessage)
            .isEqualTo("Catalog 'system' cannot be changed here.")
        assertThat(response.contentAsString).isEmpty()
    }

    private fun detail(response: MockHttpServletResponse): String = objectMapper.readTree(response.contentAsString).get("detail").asString()

    @Test
    fun `the unexpected-error message is Dutch for a Dutch browser and still hides the cause`() {
        val response = runWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE, false, IllegalStateException("boom"), acceptLanguage = "nl")

        assertThat(response.status).isEqualTo(500)
        assertThat(detail(response)).isEqualTo("Er is een onverwachte fout opgetreden.").doesNotContain("boom")
    }

    @Test
    fun `a coded validation error is translated with its arguments, and English elsewhere`() {
        val error = ValidationException("key", "Theme ID 'admin' is reserved and cannot be used", ValidationCode.KEY_RESERVED, listOf("Theme", "admin"))

        assertThat(detail(runWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE, false, error, acceptLanguage = "nl")))
            .isEqualTo("De ID 'admin' is gereserveerd en kan niet worden gebruikt voor een Theme.")
        assertThat(detail(runWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE, false, error, acceptLanguage = "en")))
            .isEqualTo("Theme ID 'admin' is reserved and cannot be used")
    }

    @Test
    fun `a generic validation error stays English in Dutch`() {
        val error = ValidationException("name", "Give the work a name")

        assertThat(detail(runWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE, false, error, acceptLanguage = "nl"))).isEqualTo("Give the work a name")
    }

    @Test
    fun `a known error without a Dutch translation falls back to its English message`() {
        val response = runWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE, false, CatalogReadOnlyException(CatalogKey("system")), acceptLanguage = "nl")

        assertThat(detail(response)).isEqualTo("Catalog 'system' cannot be changed here.")
    }

    @Test
    fun `a truncation is reported in Dutch for a Dutch browser`() {
        val response = runWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE, false, RuntimeException("x", SQLException("too long", "22001")), acceptLanguage = "nl")

        assertThat(detail(response)).isEqualTo("Een ingevoerde waarde is te lang.")
    }
}
