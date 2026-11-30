// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Date
import java.util.Locale

/** How the server writes a time before `local-time.js` rewrites it in the reader's zone (ADR 0058). */
class ScreenTimeTest {
    private val en = Locale.ENGLISH
    private val nl = Locale.forLanguageTag("nl")
    private val noonInAmsterdam = OffsetDateTime.of(2026, 11, 30, 13, 5, 7, 123_456_789, ZoneOffset.ofHours(1))

    @Test
    fun `an instant is written in UTC with its label, and marked with the instant to rewrite`() {
        val shown = ScreenTime.of(noonInAmsterdam, TimeFormat.DATETIME, en)

        assertThat(shown).isEqualTo(ShownTime("2026-11-30 12:05 UTC", "2026-11-30T12:05:07.123Z"))
    }

    @Test
    fun `every kind of instant names the same moment`() {
        val instant = noonInAmsterdam.toInstant()
        val expected = ScreenTime.of(instant, TimeFormat.DATETIME_SECONDS, en)

        assertThat(expected?.text).isEqualTo("2026-11-30 12:05:07 UTC")
        listOf(noonInAmsterdam, noonInAmsterdam.atZoneSameInstant(ZoneId.of("Asia/Tokyo")), Date.from(instant), "2026-11-30T13:05:07.123+01:00")
            .forEach { assertThat(ScreenTime.of(it, TimeFormat.DATETIME_SECONDS, en)).`as`(it.toString()).isEqualTo(expected) }
    }

    @Test
    fun `each format has its own shape, and month names follow the language`() {
        fun text(format: TimeFormat, locale: Locale = en) = ScreenTime.of(noonInAmsterdam, format, locale)!!.text

        assertThat(text(TimeFormat.DATE)).isEqualTo("2026-11-30 UTC")
        assertThat(text(TimeFormat.TIME)).isEqualTo("12:05:07 UTC")
        assertThat(text(TimeFormat.TIME_MILLIS)).isEqualTo("12:05:07.123 UTC")
        assertThat(text(TimeFormat.DAY_MONTH)).isEqualTo("30 Nov 2026 UTC")
        assertThat(text(TimeFormat.LONG)).isEqualTo("30 November 2026, 12:05 UTC")
        assertThat(text(TimeFormat.LONG, nl)).isEqualTo("30 november 2026, 12:05 UTC")
    }

    @Test
    fun `a day or a wall-clock time names no instant and is written as it is`() {
        assertThat(ScreenTime.of(LocalDate.of(2026, 11, 1), TimeFormat.MONTH_NAME, nl)).isEqualTo(ShownTime("november 2026", null))
        assertThat(ScreenTime.of(LocalDate.of(2026, 11, 1), TimeFormat.DATE, en)).isEqualTo(ShownTime("2026-11-01", null))
        assertThat(ScreenTime.of(LocalDateTime.of(2026, 11, 1, 9, 30), TimeFormat.DATETIME, en)).isEqualTo(ShownTime("2026-11-01 09:30", null))
        assertThat(ScreenTime.of("2026-11-01", TimeFormat.DATE, en)).isEqualTo(ShownTime("2026-11-01", null))
    }

    @Test
    fun `nothing is nothing, and a value that is no time is refused`() {
        assertThat(ScreenTime.of(null, TimeFormat.DATETIME, en)).isNull()
        assertThat(ScreenTime.of("not a date", TimeFormat.DATETIME, en)).isEqualTo(ShownTime("not a date", null))
        assertThatThrownBy { ScreenTime.of(42, TimeFormat.DATETIME, en) }.hasMessageContaining("Int")
    }

    @Test
    fun `a template names a format by its code`() {
        assertThat(TimeFormat.of("day-month")).isEqualTo(TimeFormat.DAY_MONTH)
        assertThatThrownBy { TimeFormat.of("fancy") }.hasMessageContaining("datetime-seconds")
    }

    @Test
    fun `the instant is cut to the millisecond, which every browser parses`() {
        assertThat(ScreenTime.isoOf(Instant.parse("2026-11-30T12:05:07.999999Z"))).isEqualTo("2026-11-30T12:05:07.999Z")
        assertThat(ScreenTime.isoOf(Instant.parse("2026-11-30T12:05:00Z"))).isEqualTo("2026-11-30T12:05:00Z")
    }

    @Test
    fun `the browser's zone is read as the forms send it, and UTC when it names none`() {
        assertThat(BrowserZone.of("Europe/Amsterdam")).isEqualTo(ZoneId.of("Europe/Amsterdam"))
        assertThat(BrowserZone.of(" +02:00 ")).isEqualTo(ZoneOffset.ofHours(2))
        assertThat(BrowserZone.of(null)).isEqualTo(ZoneOffset.UTC)
        assertThat(BrowserZone.of("")).isEqualTo(ZoneOffset.UTC)
        assertThat(BrowserZone.of("Mars/Olympus")).isEqualTo(ZoneOffset.UTC)
        assertThat(BrowserZone.startOfDay(LocalDate.of(2026, 12, 1), "Europe/Amsterdam")).isEqualTo(Instant.parse("2026-11-30T23:00:00Z"))
    }
}
