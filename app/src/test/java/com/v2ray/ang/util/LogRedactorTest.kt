package com.v2ray.ang.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.UnknownHostException

class LogRedactorTest {
    @Test
    fun linksAddressesAndIdsDisappear() {
        assertEquals("open vless://***", LogRedactor.message("open vless://b831381d-6324-4d53-ad4f-8cda48b30811@1.2.3.4:443?x=y#name"))
        assertEquals("id ***", LogRedactor.message("id b831381d-6324-4d53-ad4f-8cda48b30811"))
        assertEquals("dial ***:443 and [***]:443", LogRedactor.message("dial 203.0.113.9:443 and [2001:db8::7]:443"))
        assertEquals("at 12:34:56 v2.4.9 started 3 tasks", LogRedactor.message("at 12:34:56 v2.4.9 started 3 tasks"))
    }

    @Test
    fun errorsKeepTheirTypeAndPlaceButNotTheHost() {
        val error = IOException("Failed to connect to panel.example.com/203.0.113.9:443", UnknownHostException("vps.example.com"))
        val text = LogRedactor.stackTrace(error)
        assertFalse("example.com" in text || "203.0.113" in text, text)
        assertTrue(text.startsWith("java.io.IOException: Failed to connect to ***"), text)
        assertTrue("Caused by: java.net.UnknownHostException: ***" in text, text)
        assertTrue("LogRedactorTest" in text)
    }
}
