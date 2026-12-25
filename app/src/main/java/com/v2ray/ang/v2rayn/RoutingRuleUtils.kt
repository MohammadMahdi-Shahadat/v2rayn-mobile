package com.v2ray.ang.v2rayn

/** Port of v2rayN ServiceLib/Common/RoutingRuleUtils.cs. */
object RoutingRuleUtils {
    private val wildcardIps = setOf("0.0.0.0/0", "::/0")
    private val wildcardPorts = setOf("0-65535", "1-65535")
    private val wildcardNetworks = setOf("tcp,udp", "udp,tcp")

    data class NormalizeResult(
        val rules: List<RulesItem>,
        val finalOutboundTag: String?,
        val changed: Boolean,
        val removedCount: Int,
    )

    /** A rule without any effective constraint matches everything, so it can only be the fallback. */
    fun isCatchAllRule(rule: RulesItem?, ignoreEnabled: Boolean = false): Boolean {
        if (rule == null || rule.ruleType == RuleType.DNS) return false
        if (!rule.enabled && !ignoreEnabled) return false
        if (!rule.inboundTag.isNullOrEmpty() || !rule.domain.isNullOrEmpty()
            || !rule.protocol.isNullOrEmpty() || !rule.process.isNullOrEmpty()
        ) return false

        val wildcardIp = rule.ip.isNullOrEmpty() || rule.ip.all { it.trim() in wildcardIps }
        val wildcardPort = rule.port.isNullOrEmpty() || rule.port.trim() in wildcardPorts
        val wildcardNetwork = rule.network.isNullOrEmpty() || rule.network.trim() in wildcardNetworks
        return wildcardIp && wildcardPort && wildcardNetwork
    }

    fun finalOutboundTag(routing: RoutingItem?): String =
        routing?.finalOutboundTag?.takeIf { it.isNotEmpty() } ?: Tags.PROXY

    /**
     * Moves the first catch-all rule to the final outbound and drops the routing rules that became
     * unreachable. DNS rules are kept because the DNS generator consumes them.
     */
    fun normalize(rules: List<RulesItem>?, existingFinal: String? = null): NormalizeResult {
        val list = rules.orEmpty()
        val existing = existingFinal?.takeIf { it.isNotEmpty() }
        val index = list.indexOfFirst { isCatchAllRule(it) }
        if (index < 0) return NormalizeResult(list, existing, false, 0)

        val finalTag = list[index].outboundTag?.takeIf { it.isNotEmpty() } ?: existing ?: Tags.PROXY
        val normalized = list.take(index) + list.drop(index + 1).filter { it.ruleType == RuleType.DNS }
        return NormalizeResult(normalized, finalTag, true, list.size - normalized.size)
    }

    /** Returns null when the rule can be saved, otherwise which field is wrong. */
    fun validate(rule: RulesItem): RuleProblem? {
        if (!rule.hasMatcher) return RuleProblem.NO_MATCHER
        if (!rule.port.isNullOrBlank() && !isValidPortList(rule.port)) return RuleProblem.BAD_PORT
        rule.network?.takeIf { it.isNotBlank() }?.split(',')?.forEach {
            if (it.trim() !in setOf("tcp", "udp")) return RuleProblem.BAD_NETWORK
        }
        rule.ip?.forEach { if (!isValidIpMatcher(it)) return RuleProblem.BAD_IP }
        rule.domain?.forEach { if (!isValidDomainMatcher(it)) return RuleProblem.BAD_DOMAIN }
        return null
    }

    private fun isValidPortList(value: String): Boolean = value.split(',').all { part ->
        val range = part.trim().split('-')
        val numbers = range.map { it.trim().toIntOrNull() ?: return false }
        numbers.all { it in 0..65535 } && (numbers.size == 1 || (numbers.size == 2 && numbers[0] <= numbers[1]))
    }

    private fun isValidIpMatcher(raw: String): Boolean {
        val value = raw.trim().removePrefix("!")
        if (value.startsWith("geoip:")) return value.length > 6
        if (value.startsWith("ext:") || value.startsWith("ext-ip:")) return value.count { it == ':' } >= 2
        val address = value.substringBefore('/')
        if (!NetUtils.isIpAddress(address)) return false
        if (!value.contains('/')) return true
        val bits = value.substringAfter('/').toIntOrNull() ?: return false
        return bits in 0..(if (address.contains(':')) 128 else 32)
    }

    private fun isValidDomainMatcher(raw: String): Boolean {
        val value = raw.trim()
        if (value.isEmpty()) return false
        if (value.startsWith('#')) return true
        if (value.startsWith("regexp:")) {
            // Go RE2 is almost a subset of the JVM syntax, so a pattern Java rejects is surely broken.
            return runCatching { Regex(value.removePrefix("regexp:").replace(Tags.COMMA_ESCAPE, ",")) }.isSuccess
        }
        val prefixes = listOf("domain:", "full:", "keyword:", "dotless:", "geosite:", "ext:", "ext-domain:")
        val body = prefixes.firstOrNull { value.startsWith(it) }?.let { value.removePrefix(it) } ?: value
        return body.isNotEmpty() && body.none { it.isWhitespace() }
    }
}

enum class RuleProblem { NO_MATCHER, BAD_PORT, BAD_NETWORK, BAD_IP, BAD_DOMAIN }
