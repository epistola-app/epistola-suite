// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.i18n

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.MessageSource
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Registers [LocaleProperties] and [UiLocaleProperties] as Spring beans, and the suite's
 * [MessageSource] (ADR 0057).
 *
 * Registers [LocaleProperties] as a Spring bean. The production app also has
 * `@ConfigurationPropertiesScan`, which would cover this — but the module-level
 * `TestApplication` used by `epistola-core` integration tests does not, so the
 * explicit `@EnableConfigurationProperties` here is what keeps those tests
 * green. Mirrors the prevailing convention in this repo (`StorageConfiguration`,
 * `InstallationConfiguration`, …).
 */
@Configuration
@EnableConfigurationProperties(LocaleProperties::class, UiLocaleProperties::class)
class LocaleConfiguration {
    /**
     * Named `messageSource`, which is what makes it the application context's message source (and
     * what Thymeleaf's `#{…}` resolves against); Spring Boot's own auto-configuration backs off.
     */
    @Bean(name = ["messageSource"])
    fun messageSource(properties: UiLocaleProperties): MessageSource = EpistolaMessageSource(properties)
}
