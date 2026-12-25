package com.v2ray.ang.v2rayn

import java.util.UUID

/**
 * Pure operations on the list of rule sets. Every function returns a list with exactly one active
 * set (unless the list is empty), so callers can persist the result as it is.
 */
object RoutingSets {
    private fun newId() = UUID.randomUUID().toString().replace("-", "")

    fun active(sets: List<RoutingItem>): RoutingItem? = sets.firstOrNull { it.isActive } ?: sets.firstOrNull()

    fun activate(sets: List<RoutingItem>, id: String): List<RoutingItem> {
        val target = if (sets.any { it.id == id }) id else sets.firstOrNull { it.isActive }?.id ?: sets.firstOrNull()?.id
        return sets.mapIndexed { index, set -> set.copy(isActive = set.id == target, sort = index + 1) }
    }

    private fun repair(sets: List<RoutingItem>): List<RoutingItem> = activate(sets, active(sets)?.id.orEmpty())

    /** Gives ids to rules and moves a catch-all rule to the final outbound, as v2rayN does on save. */
    fun prepare(set: RoutingItem): RoutingItem {
        val normalized = RoutingRuleUtils.normalize(set.rules, set.finalOutboundTag)
        return set.copy(
            id = set.id.ifEmpty { newId() },
            rules = withUniqueIds(normalized.rules),
            finalOutboundTag = normalized.finalOutboundTag ?: Tags.PROXY,
        )
    }

    private fun withUniqueIds(rules: List<RulesItem>): List<RulesItem> {
        val seen = HashSet<String>()
        return rules.map { if (it.id.isNotEmpty() && seen.add(it.id)) it else it.copy(id = newId().also(seen::add)) }
    }

    fun save(sets: List<RoutingItem>, set: RoutingItem): List<RoutingItem> {
        val prepared = prepare(set)
        val exists = sets.any { it.id == prepared.id }
        return repair(if (exists) sets.map { if (it.id == prepared.id) prepared else it } else sets + prepared)
    }

    fun addAll(sets: List<RoutingItem>, imported: List<RoutingItem>): List<RoutingItem> =
        repair(sets + imported.map { prepare(it.copy(id = "", isActive = false)) })

    fun remove(sets: List<RoutingItem>, id: String): List<RoutingItem> = repair(sets.filterNot { it.id == id })

    fun duplicate(sets: List<RoutingItem>, id: String, remarks: String): List<RoutingItem> {
        val source = sets.firstOrNull { it.id == id } ?: return sets
        val copy = source.copy(remarks = remarks, rules = source.rules.map { it.copy(id = "") })
        return addAll(sets, listOf(copy))
    }

    fun <T> move(list: List<T>, from: Int, to: Int): List<T> {
        if (from !in list.indices || to !in list.indices || from == to) return list
        return list.toMutableList().apply { add(to, removeAt(from)) }
    }

    fun moveSet(sets: List<RoutingItem>, from: Int, to: Int): List<RoutingItem> = repair(move(sets, from, to))

    /** @param replace true replaces the rules, false appends to them. */
    fun importRules(set: RoutingItem, rules: List<RulesItem>, replace: Boolean): RoutingItem {
        val fresh = rules.map { it.copy(id = "") }
        return prepare(set.copy(rules = if (replace) fresh else set.rules + fresh))
    }
}
