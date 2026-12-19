package com.azzahid.jezail

import com.azzahid.jezail.core.api.ALL_INTERFACES_HOST
import com.azzahid.jezail.core.api.LOOPBACK_HOST
import com.azzahid.jezail.core.api.serverBindHost
import com.azzahid.jezail.core.services.ServerAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** P0.1 d: the notification and status never claim an address the bind does not provide. */
class ServerAddressTest {
    private val lan = { "192.168.1.20" }
    private val never = { error("device IP must not be read for a loopback bind") }

    @Test fun loopbackBindShowsLoopbackAndNeverReadsTheDeviceIp() {
        assertEquals(LOOPBACK_HOST, ServerAddress.reachable(LOOPBACK_HOST, never))
        assertEquals("127.0.0.1:8080", ServerAddress.notificationText(true, LOOPBACK_HOST, 8080, never))
        val status = ServerAddress.status(true, LOOPBACK_HOST, 8080, never)
        assertEquals("http://127.0.0.1:8080", status.url)
        assertEquals("127.0.0.1", status.ipAddress)
    }

    @Test fun lanBindShowsTheDeviceAddress() {
        assertEquals("192.168.1.20", ServerAddress.reachable(ALL_INTERFACES_HOST, lan))
        assertEquals("192.168.1.20:9000", ServerAddress.notificationText(true, ALL_INTERFACES_HOST, 9000, lan))
        assertEquals("https://192.168.1.20:9000", ServerAddress.status(true, ALL_INTERFACES_HOST, 9000, lan).url)
        assertEquals("http://127.0.0.1:9000", ServerAddress.status(true, LOOPBACK_HOST, 9000, never).url)
    }

    @Test fun stoppedServerHasNoUrlAndNoReachabilityClaim() {
        assertEquals("Stopped", ServerAddress.notificationText(false, ALL_INTERFACES_HOST, 8080, never))
        val status = ServerAddress.status(false, LOOPBACK_HOST, 8080, never)
        assertNull(status.url)
        assertFalse(status.isRunning)
        assertEquals(8080, status.port)
    }

    @Test fun defaultPreferenceYieldsLoopbackText() {
        val host = serverBindHost(exposeLan = false)
        assertEquals("127.0.0.1:8080", ServerAddress.notificationText(true, host, 8080, never))
        assertEquals("0.0.0.0", serverBindHost(exposeLan = true))
    }
}
