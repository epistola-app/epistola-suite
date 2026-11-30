// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.ui

import app.epistola.suite.common.ids.EnvironmentId
import app.epistola.suite.common.ids.EnvironmentKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.environments.commands.CreateEnvironment
import app.epistola.suite.mediator.execute
import app.epistola.suite.testing.TestNamespaces
import com.microsoft.playwright.Browser
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A browser in Europe/Amsterdam reads the UTC times the server writes in its own zone (ADR 0058):
 * the text shifts, the UTC time stays in the title, and the shapes the script writes follow the
 * zone (a day-month across midnight UTC lands on the next day). Every other UI test runs in UTC.
 */
class LocalTimeAmsterdamUiTest : BasePlaywrightTest() {

    override fun contextOptions(): Browser.NewContextOptions = Browser.NewContextOptions().setTimezoneId(AMSTERDAM)

    @Test
    fun `a time reads in Amsterdam, with UTC in the title`() {
        val tenantKey = TenantKey.of("local-time-ams-${System.nanoTime()}")
        val environment = withMediator {
            TestNamespaces.createTenant(tenantKey, "Local Time Amsterdam UI Test").execute()
            CreateEnvironment(EnvironmentId(EnvironmentKey.of("staging"), TenantId(tenantKey)), "Staging").execute()
        }
        val utc = environment.createdAt.atZoneSameInstant(ZoneId.of("UTC")).format(FORMAT)
        val amsterdam = environment.createdAt.atZoneSameInstant(ZoneId.of(AMSTERDAM)).format(FORMAT)

        gotoAndReady("/tenants/${tenantKey.value}/environments")

        val created = page.locator("[data-local-time]").first()
        assertThat(created).hasText(amsterdam)
        assertThat(created).hasAttribute("title", "$utc UTC")
    }

    @Test
    fun `a day-month shape follows the zone across midnight UTC`() {
        val tenantKey = TenantKey.of("local-time-day-${System.nanoTime()}")
        withMediator { TestNamespaces.createTenant(tenantKey, "Local Time Day UI Test").execute() }

        gotoAndReady("/tenants/${tenantKey.value}/environments")

        // 23:30 UTC on 30 November is half past midnight on 1 December in Amsterdam.
        val shown = page.evaluate("window.epistolaLocalTime.format('day-month', new Date('2026-11-30T23:30:00Z'))")
        assertThat(shown).isEqualTo("1 Dec 2026")
    }

    @Test
    fun `a clock time inside an element whose tooltip is the full time leaves that tooltip showing`() {
        val tenantKey = TenantKey.of("local-time-nest-${System.nanoTime()}")
        withMediator { TestNamespaces.createTenant(tenantKey, "Local Time Nested UI Test").execute() }
        gotoAndReady("/tenants/${tenantKey.value}/environments")

        // As ep:time-title around ep:time writes it (the consumers dashboard), swapped in by htmx.
        val titles = page.evaluate(
            """
            () => {
              const box = document.createElement('div');
              box.innerHTML = '<div data-local-time-title="2026-11-30T12:05:07.000Z" data-local-time-format="datetime-seconds" title="2026-11-30 12:05:07 UTC">' +
                '<span data-local-time="2026-11-30T12:05:07.000Z" data-local-time-format="time">12:05:07 UTC</span></div>';
              document.body.appendChild(box);
              document.dispatchEvent(new CustomEvent('htmx:load', { detail: { elt: box } }));
              const outer = box.firstElementChild, inner = outer.firstElementChild;
              return [outer.title, inner.title, inner.textContent];
            }
            """.trimIndent(),
        ) as List<*>

        assertThat(titles).`as`("the date and time in Amsterdam, not a bare UTC clock on the inner time").containsExactly("2026-11-30 13:05:07", "", "13:05:07")
    }

    private companion object {
        const val AMSTERDAM = "Europe/Amsterdam"
        val FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }
}
