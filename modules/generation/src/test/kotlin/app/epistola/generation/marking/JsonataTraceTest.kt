// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.generation.marking

import app.epistola.generation.expression.CompositeExpressionEvaluator
import app.epistola.generation.expression.ExpressionLimitException
import app.epistola.template.model.ExpressionLanguage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** What an expression is seen to read, and whether that can reach its result (contract ADR 0013). */
class JsonataTraceTest {
    private val data = mapOf(
        "name" to "Ann",
        "married" to false,
        "vip" to true,
        "partner" to mapOf("name" to "Bo"),
        "date" to "2024-01-15",
        "items" to listOf(mapOf("price" to 2, "active" to true), mapOf("price" to 3, "active" to false)),
        "tags" to listOf("a", "b"),
    )

    private fun trace(raw: String, vararg faults: DataFault, language: ExpressionLanguage = ExpressionLanguage.jsonata, variables: Map<String, Any?> = emptyMap()): Traced {
        val tracer = DataTracer(faults.toList())
        val scope = TracedScope(tracer, variables, tracer.wrap(data))
        return CompositeExpressionEvaluator().evaluateTraced(raw, language, scope, variables, tracer)
    }

    private fun Traced.presentedAt() = uses.filter { it.presented }.map { it.pointer }.toSet()
    private fun Traced.evaluatedAt() = uses.filterNot { it.presented }.map { it.pointer }.toSet()

    @Test
    fun `a value shown, formatted or computed with is presented`() {
        assertEquals(setOf("/name"), trace("name").presentedAt())
        assertEquals(setOf("/date"), trace("\$formatDate(date, 'dd-MM-yyyy')").presentedAt())
        assertEquals("15-01-2024", trace("\$formatDate(date, 'dd-MM-yyyy')").shown)
        assertEquals(setOf("/items", "/items/0/price", "/items/1/price"), trace("\$sum(items.price)").presentedAt())
        assertEquals(5.0, (trace("\$sum(items.price)").shown as Number).toDouble())
    }

    @Test
    fun `a choice between fixed texts only evaluates the data`() {
        val outcome = trace("vip ? 'Dear friend' : 'Dear sir or madam'")
        assertEquals("Dear friend", outcome.shown)
        assertEquals(false, outcome.presented)
        assertEquals(setOf("/vip"), outcome.evaluatedAt())
    }

    @Test
    fun `the branch that is not taken is not read`() {
        val none = trace("married ? partner.name : 'none'")
        assertEquals(setOf("/married"), none.evaluatedAt())
        assertEquals(false, none.presented)

        val partner = trace("vip ? partner.name : 'none'")
        assertEquals(setOf("/vip"), partner.evaluatedAt())
        assertEquals(setOf("/partner", "/partner/name"), partner.presentedAt())
    }

    @Test
    fun `a filter and a sort order only decide`() {
        val filtered = trace("items[active].price")
        assertEquals(setOf("/items/0/active", "/items/1/active"), filtered.evaluatedAt())
        assertEquals(setOf("/items", "/items/0/price"), filtered.presentedAt())

        val sorted = trace("items^(active).price")
        assertEquals(setOf("/items/0/active", "/items/1/active"), sorted.evaluatedAt())
    }

    @Test
    fun `fixed text and the current date use no data`() {
        assertEquals(false, trace("'fixed' & \$string(1 + 1)").usesData)
        assertEquals(false, trace("\$now()").usesData)
    }

    @Test
    fun `naming a list does not read what is inside it`() {
        val outcome = trace("\$count(items)", DataFault("/items/0/price", DataFault.Kind.MISSING))
        assertEquals(emptyList(), outcome.missing)
        assertEquals(setOf("/items"), outcome.presentedAt())
    }

    @Test
    fun `a missing value names what the expression wanted`() {
        val outcome = trace("customer.address.city", DataFault("/customer", DataFault.Kind.MISSING))
        assertNull(outcome.shown)
        assertEquals(listOf("/customer/address/city"), outcome.missing.map { it.pointer })
    }

    @Test
    fun `writing out a whole object finds what is missing inside it`() {
        val outcome = trace("\$string(partner)", DataFault("/partner/age", DataFault.Kind.MISSING))
        assertEquals(listOf("/partner/age"), outcome.missing.map { it.pointer })
    }

    @Test
    fun `an object with too few members is fine for the ones it has`() {
        val lacking = DataFault("/partner", DataFault.Kind.MISSING, DataFault.Lacking.Members)
        assertEquals(emptyList(), trace("partner.name", lacking).missing)
        assertEquals(listOf("/partner"), trace("partner.age", lacking).missing.map { it.pointer })
    }

    @Test
    fun `an invalid value is still computed with`() {
        val fault = DataFault("/items/0/price", DataFault.Kind.INVALID)
        val outcome = trace("\$sum(items.price)", fault)
        assertEquals(5.0, (outcome.shown as Number).toDouble())
        assertEquals(listOf(fault), outcome.invalid)
    }

    @Test
    fun `a loop variable keeps where its value came from, also by its dollar name`() {
        val held = Traced("a", listOf(DataUse("/tags/0", "a", presented = true, emptyList())))
        assertEquals(setOf("/tags/0"), trace("item", variables = mapOf("item" to held)).presentedAt())
        assertEquals(setOf("/tags/0"), trace("\$item", variables = mapOf("item" to held)).presentedAt())
        assertEquals(setOf("/tags/0"), trace("item = 'a' ? 'x' : 'y'", variables = mapOf("item" to held)).evaluatedAt())
    }

    @Test
    fun `simple paths are traced as presented`() {
        assertEquals(setOf("/items", "/items/1/price"), trace("items.1.price", language = ExpressionLanguage.simple_path).presentedAt())
    }

    @Test
    fun `an expression that fails keeps what it read`() {
        val outcome = trace("name * 2")
        assertNull(outcome.shown)
        assertEquals(setOf("/name"), outcome.presentedAt())
    }

    private fun Traced.missingAt() = missing.map { it.pointer }

    private fun lackingItems(pointer: String) = DataFault(pointer, DataFault.Kind.MISSING, DataFault.Lacking.Items(1))

    @Test
    fun `a wildcard finds what an object lacks`() {
        val fault = DataFault("/partner/age", DataFault.Kind.MISSING)
        for (raw in listOf("partner.*", "\$count(partner.*)", "\$keys(partner)", "partner.**", "**")) {
            assertEquals(listOf("/partner/age"), trace(raw, fault).missingAt(), raw)
        }
        assertEquals(emptyList(), trace("partner.name", fault).missingAt())
        assertEquals(emptyList(), trace("name", DataFault("/other", DataFault.Kind.MISSING)).missingAt())
    }

    @Test
    fun `an item that is there is not missing because its list is too short`() {
        val short = lackingItems("/items")
        for (raw in listOf("items[0].price", "items[1].price", "\$held[0].price")) {
            assertEquals(emptyList(), trace(raw, short, variables = mapOf("held" to Traced(null, emptyList()))).missingAt(), raw)
        }
        assertEquals(emptyList(), trace("tags[0]", lackingItems("/tags")).missingAt())
        assertEquals(emptyList(), trace("items.1.price", short, language = ExpressionLanguage.simple_path).missingAt())
    }

    @Test
    fun `the list as a whole, its end, and an item it does not have are missing when it is too short`() {
        val short = lackingItems("/items")
        for (raw in listOf("items[2].price", "items[-1].price", "\$sum(items.price)", "\$count(items)", "items[active].price", "items[0].price + \$count(items)")) {
            assertEquals(listOf("/items"), trace(raw, short).missingAt(), raw)
        }
        assertEquals(listOf("/items"), trace("items.2.price", short, language = ExpressionLanguage.simple_path).missingAt())
    }

    @Test
    fun `each member of an object the expression builds knows what it came from`() {
        val tracer = DataTracer(listOf(DataFault("/items/1/price", DataFault.Kind.INVALID)))
        val scope = TracedScope(tracer, emptyMap(), tracer.wrap(data))
        fun at(item: Any?, raw: String) = mapOf("item" to item).let { CompositeExpressionEvaluator().evaluateTraced(raw, ExpressionLanguage.jsonata, TracedScope(tracer, it, scope), it, tracer) }

        for (raw in listOf("items.{'p': price, 'none': nothing, 'a': active, 'in': {'q': price * 2}}", "\$map(items, function(\$i) {{'p': \$i.price, 'a': \$i.active, 'in': {'q': \$i.price * 2}}})")) {
            val list = CompositeExpressionEvaluator().evaluateTraced(raw, ExpressionLanguage.jsonata, scope, emptyMap(), tracer)
            val found = list.shown as List<*>
            assertEquals(emptyList(), tracer.aroundItems(list, found).invalid, raw)
            val (first, second) = tracer.items(list, found)
            assertEquals(emptyList(), at(first, "item.p").invalid, raw)
            assertEquals(emptyList(), at(second, "item.a").invalid, raw)
            assertEquals(listOf("/items/1/price"), at(second, "item.p").invalid.map { it.pointer }, raw)
            assertEquals(listOf("/items/1/price"), at(second, "item.in.q").invalid.map { it.pointer }, raw)
            assertEquals(listOf("/items/1/price"), at(second, "\$string(item)").invalid.map { it.pointer }, raw)
            assertEquals(3, (at(second, "item.p").shown as Number).toInt(), raw)
        }
    }

    @Test
    fun `a filter over objects the expression builds still counts for the list`() {
        val tracer = DataTracer(listOf(DataFault("/items/1/price", DataFault.Kind.INVALID)))
        val list = CompositeExpressionEvaluator().evaluateTraced("items[price > 1].{'p': price}", ExpressionLanguage.jsonata, TracedScope(tracer, emptyMap(), tracer.wrap(data)), emptyMap(), tracer)
        assertEquals(listOf("/items/1/price"), tracer.aroundItems(list, list.shown as List<*>).invalid.map { it.pointer })
    }

    @Test
    fun `equal values in a computed list each keep the one place they came from`() {
        val tracer = DataTracer(listOf(DataFault("/rows/2/v", DataFault.Kind.INVALID)))
        val rows = tracer.wrap(mapOf("rows" to List(4) { mapOf("v" to "same") }))
        val list = CompositeExpressionEvaluator().evaluateTraced("rows.v", ExpressionLanguage.jsonata, TracedScope(tracer, emptyMap(), rows), emptyMap(), tracer)
        val items = tracer.items(list, list.shown as List<*>).map { it as Traced }
        assertEquals(List(4) { listOf("/rows/$it/v") }, items.map { item -> item.uses.map { it.pointer } })
        assertEquals(listOf(false, false, true, false), items.map { it.invalid.isNotEmpty() })
    }

    @Test
    fun `an expression that reads the data without end is refused`() {
        val tracer = DataTracer(emptyList(), maxReads = 100)
        val scope = TracedScope(tracer, emptyMap(), tracer.wrap(data))
        val refused = assertFailsWith<ExpressionLimitException> {
            CompositeExpressionEvaluator().evaluateTraced("\$count([1..1000][\$\$.name = 'x'])", ExpressionLanguage.jsonata, scope, emptyMap(), tracer)
        }
        assertEquals(true, "more than 100 times" in refused.message.orEmpty(), refused.message)
    }
}
