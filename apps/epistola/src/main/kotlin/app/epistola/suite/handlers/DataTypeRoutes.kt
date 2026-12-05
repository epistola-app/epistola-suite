// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.handlers

import app.epistola.suite.htmx.CatalogScopedRoutes
import app.epistola.suite.htmx.catalogScopedRoutes
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class DataTypeRoutes(private val handler: DataTypeHandler) {
    // A data type belongs to a catalog, like its list and its pages (contract ADR 0009).
    @Bean
    fun dataTypeCatalogRoutes(): CatalogScopedRoutes = catalogScopedRoutes {
        GET("/{catalogId}/data-types", handler::list)
        "/{catalogId}/data-types".nest {
            GET("/new", handler::newForm)
            POST("", handler::create)
            GET("/{dataTypeId}", handler::detail)
            PATCH("/{dataTypeId}/schema", handler::save)
            POST("/{dataTypeId}/delete", handler::delete)
        }
    }
}
