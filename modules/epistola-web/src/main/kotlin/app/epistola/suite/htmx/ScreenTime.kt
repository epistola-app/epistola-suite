// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAccessor
import java.util.Date
import java.util.Locale

/**
 * The shapes a time takes on screen (ADR 0058). Each names its pattern; `local-time.js` writes the
 * same shapes in the reader's time zone, so a time reads the same before and after the script.
 */
enum class TimeFormat(val code: String, val pattern: String) {
    DATETIME("datetime", "yyyy-MM-dd HH:mm"),
    DATETIME_SECONDS("datetime-seconds", "yyyy-MM-dd HH:mm:ss"),
    DATE("date", "yyyy-MM-dd"),
    TIME("time", "HH:mm:ss"),
    TIME_MILLIS("time-millis", "HH:mm:ss.SSS"),
    DAY_MONTH("day-month", "d MMM yyyy"),
    LONG("long", "d MMMM yyyy, HH:mm"),
    MONTH("month", "yyyy-MM"),
    MONTH_NAME("month-name", "MMMM yyyy"),
    ;

    /** Whether this shape writes a day alone, with no clock: the only shapes a `LocalDate` can take. */
    val dateOnly: Boolean get() = pattern.none { it in "Hms" }

    companion object {
        /** The format called [code] in a template, or an error naming the ones there are. */
        fun of(code: String): TimeFormat = entries.firstOrNull { it.code == code }
            ?: throw IllegalArgumentException("Unknown time format '$code'; one of ${entries.joinToString { it.code }}")
    }
}

/**
 * A time as the server writes it: [text] in UTC (labelled), and the [instant] the browser rewrites
 * it from, or null for a value that names no instant (a day, a wall-clock time), which stays as it is.
 */
data class ShownTime(val text: String, val instant: String?)

/**
 * A sentence with a time in it (ADR 0058): [text] holds [AT] as the argument where the time goes,
 * and [at] is that time (null when the sentence names none). The two travel together because the
 * sentence alone would show the marker: a page writes it with `epistola-web/time :: timed(t, format)`,
 * which puts [at] there as `ep:time` does, and `#text.of` refuses a text that carries the marker.
 *
 * ```kotlin
 * TimedText(UiText("ep.app.usage.one", TimedText.AT), lastUsedAt)
 * ```
 */
data class TimedText(val text: UiText, val at: Instant?) {
    /** The argument of [text] where the time goes: an object no one's text can equal, written as [MARKER]. */
    object AT

    companion object {
        /**
         * What [AT] resolves to, and what `epistola-web/time` splits the sentence on; a template puts it
         * in a sentence as `#text.timeMarker`. A private-use character, so text people type never holds it.
         */
        const val MARKER = "\uE000"
    }
}

/** Whether this text, or a text among its arguments, holds [TimedText.AT]: it only reads right through `epistola-web/time :: timed`. */
internal fun UiText.carriesTimeMarker(): Boolean = args.any {
    it === TimedText.AT || (it is UiText && it.carriesTimeMarker()) || (it is UiList && it.items.any { item -> item.carriesTimeMarker() })
}

/**
 * The time zone a form sent from the browser (`local-time.js` fills every `input[data-browser-tz]`),
 * so a day or time typed in is read where the person is.
 */
object BrowserZone {
    /** The zone [raw] names (`Europe/Amsterdam`, or an offset); UTC when it is blank or names none. */
    fun of(raw: String?): ZoneId = raw?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC

    /** The start of [day] in the zone [raw] names: a date typed into a field, as the moment that day begins there. */
    fun startOfDay(day: LocalDate, raw: String?): Instant = day.atStartOfDay(of(raw)).toInstant()
}

/** Turns a value from a model into the text a page shows before `local-time.js` rewrites it. */
object ScreenTime {
    /** The label after a time written in UTC, so a page without script still reads correctly. */
    const val UTC_LABEL = "UTC"

    /**
     * [value] in [format] for a page in [locale] (month names follow the language): an instant
     * (`Instant`, `OffsetDateTime`, `ZonedDateTime`, `java.util.Date` or an ISO string with a zone)
     * in UTC with its label; a `LocalDate` or `LocalDateTime` as it is. Null for null.
     */
    fun of(value: Any?, format: TimeFormat, locale: Locale): ShownTime? {
        val formatter = DateTimeFormatter.ofPattern(format.pattern, locale)
        instantOf(value)?.let { return ShownTime("${formatter.format(it.atOffset(ZoneOffset.UTC))} $UTC_LABEL", isoOf(it)) }
        wallClockOf(value)?.let {
            require(it !is LocalDate || format.dateOnly) {
                "ep:time got a LocalDate, which has no clock for '${format.code}'; give it one of ${TimeFormat.entries.filter { f -> f.dateOnly }.joinToString { f -> f.code }}"
            }
            return ShownTime(formatter.format(it), null)
        }
        // A string that is no date at all is shown as it came.
        return (value as? String)?.let { ShownTime(it, null) }
    }

    /** The instant [value] names, or null when it names none. */
    fun instantOf(value: Any?): Instant? = when (value) {
        is Instant -> value
        is OffsetDateTime -> value.toInstant()
        is ZonedDateTime -> value.toInstant()
        is Date -> value.toInstant()
        is String -> runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
        else -> null
    }

    /** The ISO-8601 instant the browser reads: UTC, to the millisecond, which every browser parses. */
    fun isoOf(instant: Instant): String = DateTimeFormatter.ISO_INSTANT.format(instant.truncatedTo(ChronoUnit.MILLIS))

    private fun wallClockOf(value: Any?): TemporalAccessor? = when (value) {
        is LocalDate -> value
        is LocalDateTime -> value
        is String -> runCatching { LocalDate.parse(value) }.getOrNull() ?: runCatching { LocalDateTime.parse(value) }.getOrNull()
        null -> null
        else -> throw IllegalArgumentException("ep:time expects a date or a time, got ${value::class.simpleName}")
    }
}
