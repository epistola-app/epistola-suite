// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1.shared

/**
 * Thrown when a preview went over its render budget ([app.epistola.suite.documents.queries.PreviewOutcome.OverBudget]):
 * HTTP 400 via `bad-request`, with the reason as the detail, so the caller learns which limit and
 * what to make smaller instead of a 500.
 */
class PreviewOverBudgetException(reason: String) : RuntimeException(reason)
