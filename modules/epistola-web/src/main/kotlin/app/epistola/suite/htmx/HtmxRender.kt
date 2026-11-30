// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.htmx

import org.springframework.web.servlet.function.ServerRequest
import org.springframework.web.servlet.function.ServerResponse
import java.net.URI

/**
 * Renders a Thymeleaf template with HTMX-aware response handling.
 *
 * For non-boosted HTMX fragment requests: renders the specified fragment (if provided).
 * For full-page requests: either redirects (if redirectOnSuccess is set for plain requests)
 * or renders the full template.
 *
 * @param template The Thymeleaf template name (e.g., "templates/list")
 * @param fragment The fragment to render for HTMX requests (e.g., "rows" renders "templates/list :: rows")
 * @param model The model attributes to pass to the template
 * @param redirectOnSuccess URL to redirect to for non-HTMX requests (typically after form submission)
 * @return A ServerResponse with the appropriate content or redirect
 */
fun ServerRequest.render(
    template: String,
    fragment: String? = null,
    model: Map<String, Any?> = emptyMap(),
    redirectOnSuccess: String? = null,
): ServerResponse = when {
    wantsFragmentResponse && fragment != null -> {
        ServerResponse.ok().render("$template :: $fragment", model)
    }

    !isHtmx && redirectOnSuccess != null -> {
        ServerResponse.seeOther(URI.create(redirectOnSuccess)).build()
    }

    else -> {
        ServerResponse.ok().render(template, model)
    }
}

/**
 * Renders a Thymeleaf template, always returning the rendered content (no redirect).
 *
 * For non-boosted HTMX fragment requests with a fragment: renders only the fragment.
 * Otherwise: renders the full template.
 *
 * @param template The Thymeleaf template name
 * @param fragment The fragment to render for HTMX requests
 * @param model The model attributes to pass to the template
 * @return A ServerResponse with the rendered content
 */
fun ServerRequest.renderTemplate(
    template: String,
    fragment: String? = null,
    model: Map<String, Any?> = emptyMap(),
): ServerResponse {
    val templatePath = if (wantsFragmentResponse && fragment != null) {
        "$template :: $fragment"
    } else {
        template
    }
    return ServerResponse.ok().render(templatePath, model)
}

/**
 * Creates an HTMX-aware response using a Kotlin DSL.
 *
 * Supports:
 * - Single and multiple fragments (Out-of-Band swaps)
 * - Conditional rendering logic
 * - Response headers (trigger, pushUrl, reswap, retarget)
 * - Full-page fallback handling for plain, boosted, and history-restore requests
 *
 * Example usage:
 * ```kotlin
 * return request.htmx {
 *     fragment("templates/list", "rows") {
 *         "templates" to templates
 *     }
 *     oob("components/toast", "success") {
 *         "message" to "Saved!"
 *     }
 *     trigger("itemSaved")
 *     onFullPage { redirect("/templates") }
 * }
 * ```
 *
 * @param block The DSL builder block
 * @return A ServerResponse appropriate for the request type
 */
fun ServerRequest.htmx(block: HtmxResponseBuilder.() -> Unit): ServerResponse = HtmxResponseBuilder(this).apply(block).build()

/**
 * Renders a full page (wrapped in layout/shell with contentView).
 * Simplifies the common pattern of wrapping a content template inside the shell layout.
 *
 * The browser tab's title is not set here: the page template carries it, as a `title` fragment
 * next to its heading (docs/ui-i18n.md).
 *
 * Example usage:
 * ```kotlin
 * return ServerResponse.ok().page("environments/new") {
 *     "tenantId" to tenantId.value
 *     "environment" to environment
 * }
 * ```
 *
 * Equivalent to:
 * ```kotlin
 * return ServerResponse.ok().render(
 *     "layout/shell",
 *     mapOf(
 *         "contentView" to "environments/new",
 *         "tenantId" to tenantId.value,
 *         "environment" to environment,
 *     ),
 * )
 * ```
 *
 * @param contentView The template name to render as the page content (e.g., "environments/new")
 * @param model DSL builder for model attributes
 * @return A ServerResponse rendering the full page
 */
fun ServerResponse.BodyBuilder.page(
    contentView: String,
    model: ModelBuilder.() -> Unit = {},
): ServerResponse {
    val modelMap = ModelBuilder().apply(model).build()
    val pageModel = (modelMap + mapOf("contentView" to contentView)).toMutableMap()
    return this.render("layout/shell", pageModel)
}
