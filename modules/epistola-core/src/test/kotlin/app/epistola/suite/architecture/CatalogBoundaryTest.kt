// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.architecture

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * The domains depend on catalog, not the other way round: templates, themes, environments and the
 * rest name the catalog their content lives in (`CatalogId`, the version context), and catalog keeps
 * to its own ids, versions and storage. Where catalog must reach a domain, the domain implements a
 * catalog SPI that catalog collects, as environments does with
 * [app.epistola.suite.catalog.releases.CatalogDraftLifecycle].
 *
 * Checked against bytecode, like [CatalogExchangeIndependenceTest], so an inline fully qualified
 * reference counts too. Tenants is not in the list: a catalog belongs to a tenant, so catalog may
 * read it.
 *
 * [ALLOWED] is empty (ADR 0039): what is particular to a content type is its domain's
 * [app.epistola.suite.catalog.types.ResourceType], and anything else catalog needs from a domain is
 * an SPI catalog owns. A new dependency belongs behind one of those, not on this list.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CatalogBoundaryTest {
    // Only the classes the rules are about: a dependency's target is named without importing it. All of
    // the module, once per test method, took most of this JVM's heap.
    private val classes: JavaClasses =
        ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("$ROOT.catalog", "$ROOT.mediator")

    @Test
    fun `catalog depends on no domain beyond what is still listed`() {
        assertEquals(ALLOWED, dependencies("catalog", DOMAINS), "catalog -> domain dependencies; a new one belongs behind an SPI the domain implements")
    }

    @Test
    fun `the mediator depends on catalog only where it targets a catalog version`() {
        assertEquals(MEDIATOR_ALLOWED, dependencies("mediator", listOf("catalog")), "mediator -> catalog dependencies")
    }

    /** Each class of [from] (by its top-level class) with a domain of [to] it depends on, as "class -> domain". */
    private fun dependencies(from: String, to: List<String>): Set<String> = classes
        .filter { it.packageName == "$ROOT.$from" || it.packageName.startsWith("$ROOT.$from.") }
        .flatMap { source ->
            source.directDependenciesFromSelf.mapNotNull { dependency ->
                val target = dependency.targetClass.packageName
                to.firstOrNull { target == "$ROOT.$it" || target.startsWith("$ROOT.$it.") }
                    ?.let { "${source.name.substringBefore('$').removePrefix("$ROOT.")} -> $it" }
            }
        }
        .toSortedSet()

    private companion object {
        const val ROOT = "app.epistola.suite"

        val DOMAINS = listOf("templates", "themes", "stencils", "assets", "attributes", "fonts", "environments", "documents", "generation", "datatypes")

        val ALLOWED = sortedSetOf<String>()

        /** Version targeting and the log context read the catalog version a message names. */
        val MEDIATOR_ALLOWED = sortedSetOf(
            "mediator.DispatchMdc -> catalog",
            "mediator.SpringMediator -> catalog",
        )
    }
}
