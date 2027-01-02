// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.mediator

import org.slf4j.Logger
import java.sql.SQLException

/**
 * How a failed command is logged: with the message of its failure, unless PostgreSQL refused JSON for
 * a character it cannot store (SQLSTATE 22P05). That message quotes the JSON up to there, which is
 * what the caller sent.
 */
internal object CommandFailureLog {
    fun log(logger: Logger, commandName: String, failure: Exception) {
        logger.warn("Command failed command={} reason=\"{}\"", commandName, reason(failure))
    }

    private fun reason(failure: Exception): String? {
        val quotesInput = generateSequence<Throwable>(failure) { it.cause }.any { it is SQLException && it.sqlState == "22P05" }
        return if (quotesInput) "JSON the database cannot store (SQLSTATE 22P05)" else failure.message
    }
}
