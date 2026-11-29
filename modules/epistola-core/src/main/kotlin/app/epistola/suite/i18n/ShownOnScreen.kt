// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

/**
 * Declares that the constants of this enum reach a screen through `#labels.of(…)` (ADR 0057 §2).
 *
 * `#labels.of(status)` only learns the enum's type when the page renders, so no scan can tell which
 * enums are shown. A declared enum has a label `ep.label.<EnumSimpleName>.<CONSTANT>` for every
 * constant, in the bundle of the module that owns it, and the simple name is unique across bundles.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class ShownOnScreen
