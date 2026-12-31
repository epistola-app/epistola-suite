// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.datatypes.commands

import app.epistola.suite.common.ids.CatalogId
import app.epistola.suite.common.ids.DataTypeId
import app.epistola.suite.common.ids.DataTypeKey
import app.epistola.suite.common.ids.TenantId
import app.epistola.suite.common.ids.TenantKey
import app.epistola.suite.testing.default
import app.epistola.suite.validation.ValidationException
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * A data type's name, description and tags are held to what the REST contract allows (a description
 * of at most 1000 characters, at most 20 tags of at most 50), whichever surface writes them: MCP and
 * the UI reach the commands without the REST schema. The name and the tags, short labels, refuse
 * markup and control characters as a stencil's do (the stencil-picker XSS fix); the description is
 * free text where '<' is legitimate.
 */
class DataTypeFieldValidationTest {
    private val id = DataTypeId(DataTypeKey.of("address"), CatalogId.default(TenantId(TenantKey.of("testtenant"))))
    private val schema = mapOf("type" to "object")

    private fun create(
        name: String = "Address",
        description: String? = null,
        tags: List<String> = emptyList(),
    ) = CreateDataType(id, name, description, tags, schema, catalogVersion = null)

    private fun update(
        name: String = "Address",
        description: String? = null,
        tags: List<String> = emptyList(),
    ) = UpdateDataType(id, name, description, tags, schema, catalogVersion = null)

    private fun refusedField(block: () -> Unit): String = assertFailsWith<ValidationException> { block() }.field

    @Test
    fun `a description over 1000 characters is refused, on create and on update`() {
        assertEquals("description", refusedField { create(description = "x".repeat(1001)) })
        assertEquals("description", refusedField { update(description = "x".repeat(1001)) })
    }

    @Test
    fun `more than 20 tags, or a tag over 50 characters, is refused`() {
        val many = (1..21).map { "tag$it" }
        assertEquals("tags", refusedField { create(tags = many) })
        assertEquals("tags", refusedField { update(tags = many) })
        assertEquals("tags[1]", refusedField { create(tags = listOf("ok", "x".repeat(51))) })
        assertEquals("tags[0]", refusedField { update(tags = listOf("x".repeat(51))) })
    }

    @Test
    fun `a name or a tag with markup or a control character is refused`() {
        assertEquals("name", refusedField { create(name = "\"><img src=x onerror=alert(1)>") })
        assertEquals("name", refusedField { update(name = "evil${Char(0)}") })
        assertEquals("tags[0]", refusedField { create(tags = listOf("<b>")) })
        assertEquals("tags[1]", refusedField { update(tags = listOf("ok", "<img onerror=alert(1)>")) })
    }

    @Test
    fun `what the limits allow is taken, a description with angle brackets included`() {
        val tags = (1..20).map { "t".repeat(48) + "%02d".format(it) }
        val created = create(name = "Postal address", description = "a < b".padEnd(1000, '.'), tags = tags)
        assertEquals(1000, created.description!!.length)
        assertEquals(20, update(tags = tags).tags!!.size)
    }

    @Test
    fun `an update holds only what it names to the rules, and a name it does give is no blank one`() {
        assertNull(UpdateDataType(id, catalogVersion = null).name)
        assertEquals("", UpdateDataType(id, description = "", catalogVersion = null).description)
        assertEquals("name", refusedField { UpdateDataType(id, name = " ", catalogVersion = null) })
    }
}
