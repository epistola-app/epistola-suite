// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.config

import org.springframework.context.annotation.Configuration
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.standard.StandardDialect
import org.thymeleaf.standard.serializer.IStandardJavaScriptSerializer
import tools.jackson.databind.ObjectMapper
import java.io.Writer

/**
 * Configures Thymeleaf to use Spring's ObjectMapper for JavaScript serialization.
 *
 * By default, Thymeleaf creates its own internal ObjectMapper when serializing values
 * for JavaScript inlining (`th:inline="javascript"`). This bypasses Spring Boot's
 * auto-configured ObjectMapper, which means:
 * - Custom Jackson modules aren't registered
 * - Jackson 3's ObjectNode serialization doesn't work correctly
 * - Any Spring-configured serialization settings are ignored
 *
 * This configuration injects Spring's ObjectMapper into Thymeleaf's StandardDialect,
 * ensuring consistent JSON serialization throughout the application.
 *
 * @see <a href="https://github.com/thymeleaf/thymeleaf-spring/issues/311">Thymeleaf issue #311</a>
 */
@Configuration
class ThymeleafJacksonConfig(
    templateEngine: SpringTemplateEngine,
    objectMapper: ObjectMapper,
) {
    init {
        val serializer = SpringJavaScriptSerializer(objectMapper)
        templateEngine.dialects
            .filterIsInstance<StandardDialect>()
            .forEach { it.javaScriptSerializer = serializer }
    }
}

/**
 * JavaScript serializer that uses Spring's ObjectMapper for consistent JSON serialization.
 *
 * The pages inline its output into `<script type="application/json">` and read it back with
 * `JSON.parse` (the editor, theme editor and data contract islands). So `<`, `>` and `&` are
 * written as `<`, `>` and `&`: still valid JSON and JavaScript that parse to the
 * same text, and no value can end the element or open a comment in it. Rewriting `<!--` as
 * `<\!--`, as this did before, is not valid JSON and stopped those editors from opening (#1499).
 */
class SpringJavaScriptSerializer(
    private val objectMapper: ObjectMapper,
) : IStandardJavaScriptSerializer {
    override fun serializeValue(
        value: Any?,
        writer: Writer,
    ) {
        if (value == null) {
            writer.write("null")
            return
        }
        val json = objectMapper.writeValueAsString(value)
        writer.write(
            json
                .replace("<", "\\u003c")
                .replace(">", "\\u003e")
                .replace("&", "\\u0026"),
        )
    }
}
