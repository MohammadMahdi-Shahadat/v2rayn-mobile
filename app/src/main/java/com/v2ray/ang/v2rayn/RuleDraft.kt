package com.v2ray.ang.v2rayn

/** A rule as text fields, the way it is edited on the screen. */
data class RuleDraft(
    val setId: String,
    val id: String = "",
    val remarks: String = "",
    val outboundTag: String = Tags.PROXY,
    val port: String = "",
    val network: String = "",
    val domains: String = "",
    val ips: String = "",
    val processes: String = "",
    val protocols: List<String> = emptyList(),
    val inboundTags: List<String> = emptyList(),
    val enabled: Boolean = true,
    val ruleType: Int = RuleType.ALL,
) {
    val isNew: Boolean get() = id.isEmpty()

    fun toRule(): RulesItem = RulesItem(
        id = id,
        remarks = remarks.trim().ifEmpty { null },
        outboundTag = outboundTag.trim().ifEmpty { Tags.PROXY },
        port = port.filterNot { it.isWhitespace() }.ifEmpty { null },
        network = network.trim().ifEmpty { null },
        inboundTag = inboundTags.ifEmpty { null },
        ip = entries(ips),
        domain = entries(domains),
        protocol = protocols.ifEmpty { null },
        process = entries(processes),
        enabled = enabled,
        ruleType = ruleType,
    )

    companion object {
        val PROTOCOLS = listOf("http", "tls", "quic", "bittorrent")
        val NETWORKS = listOf("", "tcp", "udp", "tcp,udp")

        fun from(setId: String, rule: RulesItem) = RuleDraft(
            setId = setId, id = rule.id, remarks = rule.remarks.orEmpty(),
            outboundTag = rule.outboundTag?.ifBlank { null } ?: Tags.PROXY,
            port = rule.port.orEmpty(), network = rule.network.orEmpty(),
            domains = lines(rule.domain), ips = lines(rule.ip), processes = lines(rule.process),
            protocols = rule.protocol.orEmpty(), inboundTags = rule.inboundTag.orEmpty(),
            enabled = rule.enabled, ruleType = rule.ruleType ?: RuleType.ALL,
        )

        private fun lines(values: List<String>?) = values.orEmpty().joinToString("\n")

        /** Lines or commas separate entries. A comma inside a regular expression is written as `<COMMA>`. */
        private fun entries(text: String): List<String>? =
            text.split('\n', '\r', ',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().ifEmpty { null }
    }
}
