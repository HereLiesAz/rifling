package com.azzahid.jezail

import android.content.Intent
import com.azzahid.jezail.core.api.ALL_INTERFACES_HOST
import com.azzahid.jezail.core.api.LOOPBACK_HOST
import com.azzahid.jezail.core.api.buildServer
import io.ktor.server.netty.NettyApplicationEngine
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
        val dir = java.nio.file.Files.createTempDirectory("tls").toFile()
        try {
            val tls = com.azzahid.jezail.core.api.BridgeTls.ensure(dir, "pw".toCharArray())
            val connectors = buildServer(port = 0, host = serverBindHost(true), tls = tls).engineConfig.connectors
            assertEquals(listOf(ALL_INTERFACES_HOST), connectors.map { it.host })
            assertTrue("the network is served over TLS only", connectors.all { it is io.ktor.server.engine.EngineSSLConnectorConfig })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun lanTlsServerStartsWithANettyEngine() {
        val dir = java.nio.file.Files.createTempDirectory("tls").toFile()
        val server = try {
            val tls = com.azzahid.jezail.core.api.BridgeTls.ensure(dir, "pw".toCharArray())
            buildServer(port = 0, host = ALL_INTERFACES_HOST, tls = tls)
        } finally {
            // The key store has already been loaded into memory by the server configuration.
            dir.deleteRecursively()
        }

        try {
            assertTrue("TLS-capable Netty engine is required", server.engine is NettyApplicationEngine)
            server.start(wait = false)
            assertTrue("server engine must reach the started state", server.engine.isRunning)
        } finally {
            server.stop(gracePeriodMillis = 100, timeoutMillis = 1_000)
        }
    }

    @Test
    fun plainHttpIsNeverOfferedOffTheDevice() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { buildServer(port = 0, host = ALL_INTERFACES_HOST) }
    }

    @Test
    fun bootStartsServerOnlyWhenEnabledAndOnBootCompleted() {
        assertFalse(shouldStartOnBoot(Intent.ACTION_BOOT_COMPLETED, startOnBoot = false))
        assertFalse(shouldStartOnBoot(null, startOnBoot = true))
        assertFalse(shouldStartOnBoot("android.intent.action.SOMETHING_ELSE", startOnBoot = true))
        assertTrue(shouldStartOnBoot(Intent.ACTION_BOOT_COMPLETED, startOnBoot = true))
    }
}
