// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

/**
 * Where the text of an enum constant lives (ADR 0055): `ep.label.<Enum>.<CONSTANT>`, and
 * `….explanation` for the longer text beside it, for an enum declared [ShownOnScreen]. The one place
 * that knows the shape of the key, so `Translator.label`, `#labels` and `UiText.label` agree.
 *
 * A constant with a body is an anonymous subclass of its enum; its declaring class is still the enum,
 * so it is looked up under the enum's name, the way a constant without a body is.
 */
object EnumLabels {
    /** Whether [value]'s enum is declared [ShownOnScreen], so its constants have labels in the bundles. */
    fun isShown(value: Enum<*>): Boolean = value.declaringJavaClass.isAnnotationPresent(ShownOnScreen::class.java)

    /** The key of [value]'s label: `ep.label.<EnumSimpleName>.<CONSTANT>`. */
    fun key(value: Enum<*>): String = key(value.declaringJavaClass.simpleName, value.name)

    /** The key of a label by the enum's simple name and the constant's name, as the key index reads them. */
    fun key(enumSimpleName: String, constant: String): String = "$PREFIX$enumSimpleName.$constant"

    /** The key of the explanation beside [value]'s label. */
    fun explanationKey(value: Enum<*>): String = key(value) + EXPLANATION

    const val PREFIX = "ep.label."
    private const val EXPLANATION = ".explanation"
}
