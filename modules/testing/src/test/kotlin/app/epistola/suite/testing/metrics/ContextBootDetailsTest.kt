// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing.metrics

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.Banner
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.annotation.Configuration

/**
 * A test run boots many Spring contexts, and their count alone does not say which are worth
 * removing: most of an application module's are cheap ones a migration test starts itself. Each
 * boot is recorded with what started it and the test class that was running.
 */
class ContextBootDetailsTest {
    @Configuration(proxyBeanMethods = false)
    class Empty

    private fun bootOneMyself() = SpringApplicationBuilder(Empty::class.java)
        .web(WebApplicationType.NONE)
        .bannerMode(Banner.Mode.OFF)
        .run()
        .close()

    @Test
    fun `a context a test starts itself is recorded under the code that started it and its test class`() {
        bootOneMyself()

        val mine = TestRunMetrics.contextBootDetails.filter { it.startedBy == "ContextBootDetailsTest.bootOneMyself" }
        assertThat(mine).hasSize(1)
        assertThat(mine.single().testClass).isEqualTo(ContextBootDetailsTest::class.java.name)
    }
}
