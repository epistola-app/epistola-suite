// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.htmx.CatalogScopedRoutes
import app.epistola.suite.htmx.catalogScopedRoutes
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class TextRoutes(private val handler: TextHandler) {
    // A standard text belongs to a catalog, like its list and its pages (docs/standard-texts.md).
    @Bean
    fun textCatalogRoutes(): CatalogScopedRoutes = catalogScopedRoutes {
        GET("/{catalogId}/texts", handler::list)
        "/{catalogId}/texts".nest {
            GET("/new", handler::newForm)
            POST("", handler::create)
            GET("/{textId}", handler::detail)
            PATCH("/{textId}", handler::save)
            POST("/{textId}/delete", handler::delete)
        }
    }
}
