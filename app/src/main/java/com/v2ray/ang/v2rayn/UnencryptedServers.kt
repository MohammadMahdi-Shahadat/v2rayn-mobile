package com.v2ray.ang.v2rayn

/**
 * Port of v2rayN's InsecureNodeChecker. Current Xray refuses a whole config that contains a VLESS
 * or Trojan server without encryption on a public address, so such servers must be left out of
 * groups and explained to the user instead of failing with a core error.
 */
object UnencryptedServers {
    private val privateSuffixes =
        listOf("lan", "localdomain", "example", "invalid", "localhost", "test", "local", "home.arpa", "internal")

    fun isRefusedByCore(protocol: String, security: String?, vlessEncryption: String?, address: String?): Boolean {
        val isVless = protocol.equals("vless", true)
        if (!isVless && !protocol.equals("trojan", true)) return false
        if (security == "tls" || security == "reality") return false
        if (isVless && !vlessEncryption.isNullOrEmpty() && vlessEncryption != "none") return false

        val host = address?.trim()?.removeSurrounding("[", "]")?.trimEnd('.')?.lowercase().orEmpty()
        if (host.isEmpty()) return false
        if (NetUtils.isIpAddress(host)) return !isPrivate(host)
        if (!host.contains('.')) return false
        return privateSuffixes.none { host == it || host.endsWith(".$it") }
    }

    private fun isPrivate(ip: String): Boolean {
        val address = java.net.InetAddress.getByName(ip)
        val bytes = address.address
        val uniqueLocalV6 = bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC
        return address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress || uniqueLocalV6
    }
}
