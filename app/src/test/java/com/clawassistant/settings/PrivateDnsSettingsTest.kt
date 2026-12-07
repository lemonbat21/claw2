package com.clawassistant.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrivateDnsSettingsTest {
    @Test
    fun customModeAcceptsProviderHostnames() {
        assertEquals("dns.example.com", PrivateDnsSettings.providerHostname(" dns.example.com. "))
        assertEquals("xn--bcher-kva.example", PrivateDnsSettings.providerHostname("bücher.example"))
    }

    @Test
    fun customModeRejectsAddressesUrlsAndInvalidLabels() {
        for (input in listOf("", "1.1.1.1", "::1", "https://dns.example.com", "dns.example.com:853",
            "dns..example.com", "-dns.example.com", "dns example.com")) {
            assertNull(input, PrivateDnsSettings.providerHostname(input))
        }
    }
}
