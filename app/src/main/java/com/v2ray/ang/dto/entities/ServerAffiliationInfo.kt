package com.v2ray.ang.dto.entities

data class ServerAffiliationInfo(
    var testDelayMillis: Long = 0L,
    /** Bytes per second of the last download test, -1 when it failed and 0 when it never ran. */
    var downloadSpeed: Long = 0L,
)
