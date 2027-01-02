// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.documents

import app.epistola.suite.validation.ValidationCode
import app.epistola.suite.validation.validate

/**
 * The caller's context on a generation request (contract 2.2, `context`, epistola-suite#1590): data
 * of the caller's own, which Epistola stores with the request and returns unchanged on its result
 * line and on the job's item. Epistola does not read it: it never reaches a template, and is never
 * logged, traced or indexed. So a refusal names the key it is about, never a value.
 *
 * The contract's limits, checked here rather than only by the generated Bean Validation (which
 * checks the member count alone), so every way into the generation commands holds to them.
 */
object CallerContexts {
    const val MAX_MEMBERS = 25
    const val MAX_KEY_LENGTH = 64
    const val MAX_VALUE_LENGTH = 255

    /** Keys and values together, in UTF-8 bytes. */
    const val MAX_BYTES = 3072

    private val KEY = Regex("^[A-Za-z0-9_.-]+$")

    /**
     * Refuses [context] when it breaks a limit, naming [field] (`context`, or `items[3].context` in a
     * batch). Nothing is cut off. A null or empty context passes.
     */
    fun validate(field: String, context: Map<String, String>?) {
        if (context == null) return
        validate(field, context.size <= MAX_MEMBERS, ValidationCode.MAX_ITEMS) { "at most $MAX_MEMBERS members" }
        for ((key, value) in context) {
            validate(field, key.length <= MAX_KEY_LENGTH, ValidationCode.MAX_LENGTH) { "a key is at most $MAX_KEY_LENGTH characters" }
            validate(field, KEY.matches(key), ValidationCode.PATTERN) { "a key is 1 to $MAX_KEY_LENGTH letters, digits, '_', '.' or '-'" }
            validate("$field.$key", '\u0000' !in value, ValidationCode.PATTERN) { "a NUL character cannot be stored" }
            validate("$field.$key", value.length <= MAX_VALUE_LENGTH, ValidationCode.MAX_LENGTH) { "at most $MAX_VALUE_LENGTH characters" }
        }
        val bytes = context.entries.sumOf { (key, value) -> key.toByteArray(Charsets.UTF_8).size + value.toByteArray(Charsets.UTF_8).size }
        validate(field, bytes <= MAX_BYTES, ValidationCode.CONTEXT_TOO_LARGE) {
            "keys and values together are at most $MAX_BYTES bytes of UTF-8; this one is $bytes"
        }
    }
}
