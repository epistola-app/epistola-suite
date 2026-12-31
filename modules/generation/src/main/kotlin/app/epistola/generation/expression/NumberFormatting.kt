// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.expression

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * How `$formatLocaleNumber` writes a number, shared with the placeholders of supplied rich text, so a
 * number in a text reads exactly as the same number in the template.
 */
object NumberFormatting {
    /**
     * [value], a number or a string holding one, written with the [DecimalFormat] [picture]
     * (`#,##0.00`) in [locale]'s separators: `1,234.56` in English, `1.234,56` in Dutch. [value] as a
     * string when it is no number, or [picture] is not a picture.
     */
    fun format(value: Any, picture: String, locale: Locale): String {
        val number = (value as? Number)?.toDouble() ?: value.toString().toDoubleOrNull() ?: return value.toString()
        return try {
            DecimalFormat(picture, DecimalFormatSymbols(locale)).format(number)
        } catch (_: Exception) {
            value.toString()
        }
    }
}
