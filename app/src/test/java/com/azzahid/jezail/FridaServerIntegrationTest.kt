package com.azzahid.jezail

import android.content.Context
import android.util.Log
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.services.stopFridaForServerShutdown
import com.azzahid.jezail.core.api.configureRouting
import com.azzahid.jezail.core.api.configureServer
import com.azzahid.jezail.features.managers.FridaManager
import com.azzahid.jezail.features.managers.ShellResult
import com.azzahid.jezail.features.managers.ShellRunner
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Exercises the production Frida route with the production AuthPlugin and a fake root shell. */
class FridaServerIntegrationTest {
    private val appContextField = JezailApp::class.java.getDeclaredField("appContext").apply { isAccessible = true }
    private var previousContext: Any? = null
    private val token = "integration-test-token"
    private val commands = mutableListOf<String>()
    private val pinnedDigest = "f".repeat(64)

    @Before
    fun setup() {
        previousContext = runCatching { appContextField.get(null) }.getOrNull()
        val context = mockk<Context>()
        every { context.assets } throws java.io.IOException("no assets in unit tests")
        appContextField.set(null, context)

        mockkStatic(Log::class)
        every { Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0

        mockkObject(Preferences)
        every { Preferences.authToken } returns token
        every { Preferences.fridaBinaryName } returns "frida-server"
        every { Preferences.fridaPort } returns 27042

        FridaManager.binaryExists = { true }
        FridaManager.sleeper = {}
        FridaManager.trackedPid = null
        FridaManager.shell = ShellRunner { batch ->
            batch.forEach(commands::add)
            val results = batch.map { command ->
                when {
                    command.startsWith("getprop ro.product.cpu.abi") ->
                        ShellResult(true, listOf("arm64-v8a"), emptyList(), 0)
                    command.startsWith("pgrep") ->
                        ShellResult(false, emptyList(), emptyList(), 1)
                    command.startsWith("sha256sum") ->
                        ShellResult(true, listOf("$pinnedDigest  /data/local/tmp/.jezail/frida/frida-server"), emptyList(), 0)
                    else -> ShellResult(true, emptyList(), emptyList(), 0)
                }
            }
            results.firstOrNull { !it.isSuccess } ?: results.last()
        }
    }

    @After
    fun teardown() {
        appContextField.set(null, previousContext)
        unmockkObject(Preferences)
        unmockkStatic(Log::class)
        FridaManager.shell = com.azzahid.jezail.features.managers.LibsuShellRunner
        FridaManager.sleeper = { Thread.sleep(it) }
        FridaManager.binaryExists = { it.exists() }
        FridaManager.trackedPid = null
    }

    @Test
    fun authenticatedStartRejectsAnUnpinnedBinaryBeforeAnyLaunchCommand() = testApplication {
        application {
            configureServer()
            configureRouting()
        }

        val response = client.post("/api/frida/start") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(commands.any { it.startsWith("sha256sum") })
        assertFalse(commands.any { it.startsWith("nohup") || it.startsWith("chmod +x") })
    }

    @Test
    fun serverShutdownCleanupRunsFridaStopOnASeparateThread() {
        val caller = Thread.currentThread()
        var stopThread: Thread? = null
        val worker = stopFridaForServerShutdown {
            stopThread = Thread.currentThread()
            true
        }
        worker.join(5_000)

        assertFalse("Frida cleanup worker must finish", worker.isAlive)
        assertNotNull(stopThread)
        assertTrue("Frida cleanup must not block the server lifecycle thread", stopThread !== caller)
        assertEquals(worker, stopThread)
    }
}
