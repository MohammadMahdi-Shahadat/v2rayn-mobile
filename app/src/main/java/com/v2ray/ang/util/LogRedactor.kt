package com.v2ray.ang.util

/**
 * Takes server data out of log text. Links carry passwords, and error messages of the network
 * classes carry the address of the server or of the subscription.
 */
object LogRedactor {
    private const val HIDDEN = "***"
    private const val MAX_FRAMES = 14
    private const val MAX_CAUSES = 4

    private val link = Regex("""\b([a-zA-Z][a-zA-Z0-9+.-]{1,20})://[^\s"'<>]+""")
    private val uuid = Regex("""\b[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}\b""")
    private val ipv4 = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
    private val ipv6 = Regex("""(?<![\w:])(?=(?:[0-9a-fA-F]*:){3})[0-9a-fA-F:]{6,}(?![\w:])""")
    private val hostName = Regex("""\b(?:[a-zA-Z0-9_](?:[a-zA-Z0-9_-]*[a-zA-Z0-9_])?\.)+[a-zA-Z][a-zA-Z0-9-]*[a-zA-Z0-9]\b""")

    fun message(text: String): String = text
        .replace(link) { it.groupValues[1] + "://" + HIDDEN }
        .replace(uuid, HIDDEN)
        .replace(ipv4, HIDDEN)
        .replace(ipv6, HIDDEN)

    /** Class names and positions stay, because they are what a bug report needs. */
    fun stackTrace(error: Throwable): String = buildString {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSES) {
            if (depth > 0) append("\nCaused by: ")
            append(current.javaClass.name)
            current.message?.let { append(": ").append(message(it).replace(hostName, HIDDEN)) }
            current.stackTrace.take(MAX_FRAMES).forEach { append("\n\tat ").append(it) }
            current = current.cause?.takeIf { it !== current }
            depth++
        }
    }
}
