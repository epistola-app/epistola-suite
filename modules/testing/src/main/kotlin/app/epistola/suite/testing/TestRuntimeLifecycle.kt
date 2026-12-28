// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing

import app.epistola.suite.testing.metrics.TestRunMetrics
import org.slf4j.LoggerFactory
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.event.ContextClosedEvent
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates JVM-wide test resources that are shared across Spring test contexts.
 *
 * Spring closes cached test contexts from a JVM shutdown hook. Testcontainers also
 * cleans up from shutdown hooks. Since hook ordering is undefined, a raw container
 * hook can stop Postgres while Spring beans are still running `@PreDestroy` logic.
 * This coordinator gives test workers an explicit order: close Spring contexts,
 * then stop the shared Postgres container.
 */
object TestRuntimeLifecycle {
    private val log = LoggerFactory.getLogger(TestRuntimeLifecycle::class.java)
    private val lock = Any()
    private val shutdownStarted = AtomicBoolean(false)
    private val contexts = Collections.newSetFromMap(IdentityHashMap<ConfigurableApplicationContext, Boolean>())

    @Volatile
    private var sharedPostgres: PostgreSQLContainer? = null

    init {
        Runtime.getRuntime().addShutdownHook(
            Thread(::shutdown, "epistola-test-runtime-shutdown"),
        )
    }

    fun registerContext(context: ConfigurableApplicationContext) {
        synchronized(lock) {
            if (shutdownStarted.get()) return
            contexts.add(context)
        }
        context.addApplicationListener { event ->
            if (event is ContextClosedEvent) {
                synchronized(lock) {
                    contexts.remove(context)
                }
            }
        }
    }

    /**
     * The PostgreSQL major version the shared container runs. The oldest supported version by
     * default, because a feature only a newer server has is what an older installation fails on —
     * and a suite that only ever runs on the newest server cannot notice. `-PtestPostgresVersion=18`
     * sets the system property; read here too so a test started from the IDE matches Gradle.
     */
    val postgresMajorVersion: Int = System.getProperty("epistola.test.postgres.version", "17").toInt()

    /**
     * A PostgreSQL container configured the way the suite needs, not yet started. The shared container
     * comes from [postgres]; call this only for a test that needs a server of another version, and
     * stop what it returns.
     */
    fun newPostgresContainer(majorVersion: Int): PostgreSQLContainer {
        // RAM-backed, and the mount point depends on the image. PostgreSQL 18's stores its cluster in
        // a major-version subdirectory (/var/lib/postgresql/18/docker) and refuses to start at all if
        // it finds a mount on the old .../data path. 17 and earlier keep it at .../data and declare
        // that path a VOLUME, so a tmpfs on the parent would not fail — it would be shadowed by an
        // anonymous disk volume, and the suite would quietly run from disk.
        val dataMount = if (majorVersion >= 18) "/var/lib/postgresql" else "/var/lib/postgresql/data"
        return PostgreSQLContainer(DockerImageName.parse("postgres:$majorVersion"))
            .withTmpFs(mapOf(dataMount to "rw"))
            // Every Spring test context gets its own database inside this one server, so they all
            // draw on one connection budget. Postgres defaults to 100, which the suite outgrew:
            // enough cached contexts holding pooled connections and the next context to start
            // fails to connect at all with "sorry, too many clients already", taking every test
            // sharing it down as a context-load failure. The pools are also bounded (see each
            // module's application-test) — this is the headroom, not the fix.
            .withCommand("postgres", "-c", "max_connections=400")
            // No password asked. Authenticating with one costs the client 4,096 rounds of SHA-256
            // (SCRAM) for every new connection: 9 ms of processor time against under 1 ms, and a
            // module's run opens hundreds of them (TestPostgresAuthenticationTest).
            .withEnv("POSTGRES_HOST_AUTH_METHOD", "trust")
            // Starting a container is a few calls to the container engine, and one of them sometimes
            // gets no answer: a full local suite on Podman failed once with `NoHttpResponseException`
            // while starting this container, and passed on its own. Testcontainers removes a failed
            // attempt's container and tries again, so a start gets two more tries; a real failure
            // (a bad image, a server that will not come up) still fails all three.
            .withStartupAttempts(STARTUP_ATTEMPTS)
    }

    /** How many times a container start is tried; see [newPostgresContainer]. */
    const val STARTUP_ATTEMPTS = 3

    fun postgres(): PostgreSQLContainer {
        sharedPostgres?.let { return it }
        synchronized(lock) {
            sharedPostgres?.let { return it }
            check(!shutdownStarted.get()) { "Test runtime is already shutting down" }
            val container = newPostgresContainer(postgresMajorVersion)
            val startNanos = System.nanoTime()
            container.start()
            TestRunMetrics.recordPostgresStartupNanos(System.nanoTime() - startNanos)
            sharedPostgres = container
            return container
        }
    }

    fun shutdown() {
        if (!shutdownStarted.compareAndSet(false, true)) return
        closeSpringContexts()
        stopPostgres()
    }

    private fun closeSpringContexts() {
        val snapshot = synchronized(lock) {
            contexts.toList()
        }.sortedByDescending { it.parentDepth() }

        snapshot.forEach { context ->
            if (context.isClosed) return@forEach
            try {
                context.close()
            } catch (e: Exception) {
                log.warn("Failed to close Spring test context during ordered test shutdown", e)
            }
        }

        synchronized(lock) {
            contexts.removeAll(snapshot.toSet())
        }
    }

    private fun stopPostgres() {
        val container = synchronized(lock) {
            val current = sharedPostgres
            sharedPostgres = null
            current
        } ?: return

        try {
            container.stop()
        } catch (e: Exception) {
            log.warn("Failed to stop shared test Postgres container", e)
        }
    }

    private fun ConfigurableApplicationContext.parentDepth(): Int {
        var depth = 0
        var current = parent
        while (current != null) {
            depth += 1
            current = current.parent
        }
        return depth
    }
}
