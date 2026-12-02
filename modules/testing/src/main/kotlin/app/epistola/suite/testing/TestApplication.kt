// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing

import org.springframework.boot.autoconfigure.SpringBootApplication

/**
 * Test application configuration for epistola-core module tests.
 *
 * This is a minimal Spring Boot application configuration that enables
 * component scanning and autoconfiguration for the core module's test suite.
 *
 * It declares no JSON mapper of its own: it sits under `app.epistola.suite`, so the application's
 * own scan picks it up in app tests too, and a mapper bean here replaced Boot's in every one of
 * them, leaving out the `JacksonModule` beans production registers. Boot's mapper finds the Kotlin
 * module by itself.
 */
@SpringBootApplication(scanBasePackages = ["app.epistola.suite"])
class TestApplication
