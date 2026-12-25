package com.v2ray.ang.v2rayn

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RoutingSetsTest {
    private val rule = RulesItem(outboundTag = "direct", ip = listOf("geoip:ir"))
    private val sets = RoutingSets.addAll(emptyList(), listOf("a", "b", "c").map { RoutingItem(remarks = it, rules = listOf(rule)) })

    private fun activeNames(list: List<RoutingItem>) = list.filter { it.isActive }.map { it.remarks }

    @Test
    fun `exactly one set is always active`() {
        assertEquals(listOf("a"), activeNames(sets))
        val second = RoutingSets.activate(sets, sets[1].id)
        assertEquals(listOf("b"), activeNames(second))
        assertEquals(listOf("b"), activeNames(RoutingSets.activate(second, "missing")))
        assertEquals(listOf("a"), activeNames(RoutingSets.remove(second, second[1].id)))
        assertEquals(listOf("b"), activeNames(RoutingSets.remove(second, second[0].id)))
        assertTrue(RoutingSets.remove(RoutingSets.remove(RoutingSets.remove(sets, sets[0].id), sets[1].id), sets[2].id).isEmpty())
    }

    @Test
    fun `ids are unique after import and duplicate`() {
        val twins = RoutingSets.importRules(RoutingItem(), listOf(rule.copy(id = "x"), rule.copy(id = "x")), replace = true)
        assertEquals(2, twins.rules.map { it.id }.toSet().size)
        val copied = RoutingSets.duplicate(sets, sets[0].id, "a2")
        assertEquals(4, copied.map { it.id }.toSet().size)
        assertEquals(4, copied.flatMap { it.rules }.map { it.id }.toSet().size)
        assertEquals(listOf("a"), activeNames(copied))
    }

    @Test
    fun `import appends or replaces and extracts the final outbound`() {
        val catchAll = RulesItem(outboundTag = "direct", port = "0-65535")
        val appended = RoutingSets.importRules(sets[0], listOf(rule, catchAll), replace = false)
        assertEquals(2, appended.rules.size)
        assertEquals("direct", appended.finalOutboundTag)
        assertEquals(1, RoutingSets.importRules(sets[0], listOf(rule), replace = true).rules.size)
    }

    @Test
    fun `moving keeps order and activation`() {
        val moved = RoutingSets.moveSet(sets, 0, 2)
        assertEquals(listOf("b", "c", "a"), moved.map { it.remarks })
        assertEquals(listOf(1, 2, 3), moved.map { it.sort })
        assertEquals(listOf("a"), activeNames(moved))
        assertEquals(listOf(1, 2, 3), RoutingSets.move(listOf(1, 2, 3), 0, 9))
    }
}
