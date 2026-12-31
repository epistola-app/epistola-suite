// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.expression

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAccessor
import java.util.Locale

/**
 * How `$formatDate` writes a date, shared with the fields of supplied rich text, so a date in a text
 * reads exactly as the same date in the template.
 */
object DateFormatting {
    /**
     * [value], an ISO date or date-time, written with the [DateTimeFormatter] [pattern] in [locale]:
     * plain dates (`2024-01-15`), local date-times (`2024-01-15T14:30:00`), offset date-times
     * (`2024-01-15T14:30:00+02:00`) and UTC (`…Z`). An offset date-time is moved to [timeZone]
     * first; a local one is taken to be in it already. [value] itself when it is not such a date,
     * or [pattern] is not a pattern.
     */
    fun format(value: String, pattern: String, locale: Locale, timeZone: ZoneId): String {
        val temporal = parse(value, timeZone) ?: return value
        return try {
            DateTimeFormatter.ofPattern(pattern, locale).format(temporal)
        } catch (_: Exception) {
            value
        }
    }

    private fun parse(value: String, timeZone: ZoneId): TemporalAccessor? = tryParse { OffsetDateTime.parse(value).atZoneSameInstant(timeZone) }
        ?: tryParse { LocalDateTime.parse(value).atZone(timeZone) }
        ?: tryParse { LocalDate.parse(value) }

    private inline fun <T> tryParse(block: () -> T): T? = try {
        block()
    } catch (_: Exception) {
        null
    }
}
