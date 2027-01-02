// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.demo

import app.epistola.suite.applications.Application
import app.epistola.suite.applications.commands.SetApplicationEmbedOrigins
import app.epistola.suite.applications.queries.ListApplications
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.mediator.execute
import app.epistola.suite.mediator.query
import app.epistola.suite.testing.IntegrationTestBase
import app.epistola.suite.testing.TestcontainersConfiguration
import app.epistola.suite.testing.UnloggedTablesTestConfiguration
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

/** A demo on a developer's own computer, where the applications next to it may show its forms (#1746). */
@Import(
    TestcontainersConfiguration::class,
    UnloggedTablesTestConfiguration::class,
    app.epistola.suite.testing.TestSecurityContextConfiguration::class,
)
@SpringBootTest(
    classes = [EpistolaDemoApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "management.server.port=0",
        "epistola.demo.enabled=true",
        "epistola.generation.polling.enabled=false",
        "epistola.generation.interactive.public-base-url=http://localhost:4000",
        "epistola.generation.interactive.allow-http-localhost=true",
    ],
)
class DemoLocalApplicationsIT : IntegrationTestBase() {

    @Autowired
    private lateinit var loader: DemoLoader

    @Test
    fun `the applications developed against the demo may show its forms, until somebody sets a list of their own`() {
        val known = arrayOf("http://localhost:4200", "http://localhost:8080", "http://localhost:4180")
        assertThat(demoApplication().allowedEmbedOrigins).containsExactlyInAnyOrder(*known)
        assertThat(demoApplication().allowedReturnUrls).containsExactlyInAnyOrder(*known)

        withMediator { SetApplicationEmbedOrigins(TENANT, demoApplication().id, listOf("http://localhost:3000")).execute() }
        loader.run(DefaultApplicationArguments())

        assertThat(demoApplication().allowedEmbedOrigins).`as`("after the next start").containsExactly("http://localhost:3000")
    }

    private fun demoApplication(): Application = withMediator { ListApplications(TENANT).query() }.single { it.name == "Demo application" }

    private companion object {
        val TENANT = TenantKey.of(DemoLoader.DEMO_TENANT_ID)
    }
}
