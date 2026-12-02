// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.generation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import java.time.Duration

/** A preview, which someone waits for on a request thread, gets the shorter deadline (EPIS-2026-009). */
class RenderLimitsPropertiesTest {

    @Test
    fun `each purpose gets its own deadline and the shared element cap`() {
        val properties = RenderLimitsProperties()

        assertThat(properties.forPurpose(RenderPurpose.PREVIEW).timeout).isEqualTo(Duration.ofSeconds(5))
        assertThat(properties.forPurpose(RenderPurpose.GENERATION).timeout).isEqualTo(Duration.ofSeconds(15))
        assertThat(properties.forPurpose(RenderPurpose.PREVIEW).maxElements).isEqualTo(20_000)
    }

    @Test
    fun `an installation with larger documents raises the budget through its environment`() {
        val environment = StandardEnvironment()
        // Spring maps EPISTOLA_GENERATION_RENDERLIMITS_*-style names only for a source named like the
        // real system environment, so the test source carries that suffix.
        environment.propertySources.addFirst(
            SystemEnvironmentPropertySource(
                "test-systemEnvironment",
                mapOf(
                    "EPISTOLA_GENERATION_RENDERLIMITS_MAXELEMENTS" to "100000",
                    "EPISTOLA_GENERATION_RENDERLIMITS_GENERATIONTIMEOUT" to "2m",
                    "EPISTOLA_GENERATION_RENDERLIMITS_PREVIEWTIMEOUT" to "10s",
                ),
            ),
        )

        val properties = Binder(ConfigurationPropertySources.get(environment))
            .bindOrCreate("epistola.generation.render-limits", RenderLimitsProperties::class.java)

        assertThat(properties.forPurpose(RenderPurpose.GENERATION).maxElements).isEqualTo(100_000)
        assertThat(properties.forPurpose(RenderPurpose.GENERATION).timeout).isEqualTo(Duration.ofMinutes(2))
        assertThat(properties.forPurpose(RenderPurpose.PREVIEW).timeout).isEqualTo(Duration.ofSeconds(10))
    }
}
