// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing

import org.jdbi.v3.core.Jdbi
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Two writers that really overlap: runs [hold] in a transaction on this thread, starts [contend] on
 * another, and commits only once the database reports [contend] waiting for a lock that transaction
 * holds, after doing [then] in it. So [contend] read what was there before [hold], and writes after it. Returns what [contend]
 * did; needs no sleep, and fails when the two never meet.
 */
internal fun <T> whileHeldOpen(jdbi: Jdbi, transactionManager: PlatformTransactionManager, hold: () -> Unit, then: () -> Unit = {}, contend: () -> T): T {
    lateinit var contender: CompletableFuture<T>
    TransactionTemplate(transactionManager).executeWithoutResult {
        hold()
        val holder = jdbi.withHandle<Int, Exception> { it.createQuery("SELECT pg_backend_pid()").mapTo(Int::class.java).one() }
        contender = CompletableFuture.supplyAsync(contend) { Thread(it, "contender").start() }
        // Asked from a thread outside this transaction, on a connection of its own.
        CompletableFuture.runAsync({ awaitBlockedBehind(jdbi, holder, contender) }) { Thread(it, "lock-watcher").start() }.join()
        then()
    }
    return contender.get(HOLD_SECONDS, TimeUnit.SECONDS)
}

private fun awaitBlockedBehind(jdbi: Jdbi, holder: Int, contender: CompletableFuture<*>) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(HOLD_SECONDS)
    while (System.nanoTime() < deadline) {
        val blocked = jdbi.withHandle<Boolean, Exception> { handle ->
            handle.createQuery("SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE :holder = ANY(pg_blocking_pids(pid)))")
                .bind("holder", holder).mapTo(Boolean::class.java).one()
        }
        if (blocked) return
        check(!contender.isDone) { "the second writer finished without waiting for the first: ${runCatching { contender.join() }}" }
        Thread.onSpinWait()
    }
    error("the second writer never waited for the first")
}

private const val HOLD_SECONDS = 30L
