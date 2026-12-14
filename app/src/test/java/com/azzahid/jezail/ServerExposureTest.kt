package com.azzahid.jezail

import android.content.Intent
import com.azzahid.jezail.core.api.ALL_INTERFACES_HOST
import com.azzahid.jezail.core.api.LOOPBACK_HOST
import com.azzahid.jezail.core.api.buildServer
import com.azzahid.jezail.core.api.serverBindHost
import com.azzahid.jezail.core.receivers.shouldStartOnBoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P0.1: the privileged server is local-only and never starts without an explicit request. */
class ServerExposureTest {

    @Test
    fun bindHostIsLoopbackUnlessLanExposureIsEnabled() {
        assertEquals(LOOPBACK_HOST, serverBindHost(exposeLan = false))
        assertEquals(ALL_INTERFACES_HOST, serverBindHost(exposeLan = true))
    }

    @Test
    fun builtServerBindsLoopbackByDefault() {
        val hosts = buildServer(port = 0).engineConfig.connectors.map { it.host }
        assertEquals(listOf(LOOPBACK_HOST), hosts)
    }

    @Test
    fun builtServerBindsAllInterfacesOnlyWhenAskedExplicitly() {
        val hosts = buildServer(port = 0, host = serverBindHost(true)).engineConfig.connectors.map { it.host }
        assertEquals(listOf(ALL_INTERFACES_HOST), hosts)
    }

    @Test
    fun bootStartsServerOnlyWhenEnabledAndOnBootCompleted() {
        assertFalse(shouldStartOnBoot(Intent.ACTION_BOOT_COMPLETED, startOnBoot = false))
        assertFalse(shouldStartOnBoot(null, startOnBoot = true))
        assertFalse(shouldStartOnBoot("android.intent.action.SOMETHING_ELSE", startOnBoot = true))
        assertTrue(shouldStartOnBoot(Intent.ACTION_BOOT_COMPLETED, startOnBoot = true))
    }
}
