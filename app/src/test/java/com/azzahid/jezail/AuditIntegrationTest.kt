package com.azzahid.jezail

import com.azzahid.jezail.core.api.AuthPlugin
import com.azzahid.jezail.core.api.isAuditedOperation
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.AuditLog
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.data.models.Success
import com.azzahid.jezail.core.utils.AnySerializer
import com.azzahid.jezail.features.managers.AuthManager
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.reflect.KClass

/** P0.6: authorization decisions, pairing outcomes and revocation are recorded, without sensitive values. */
class AuditIntegrationTest {

    private lateinit var dir: File
    private lateinit var log: AuditLog
    private var storedPin = ""
    private var storedToken = ""

    @Before
    fun setup() {
        dir = Files.createTempDirectory("audit-int").toFile()
        log = AuditLog(File(dir, "audit.log"))
        Audit.override = log
        storedPin = ""
        storedToken = ""
        mockkObject(Preferences)
        every { Preferences.authPin = any() } answers { storedPin = firstArg() }
        every { Preferences.authPin } answers { storedPin }
        every { Preferences.authToken = any() } answers { storedToken = firstArg() }
        every { Preferences.authToken } answers { storedToken }
        mockkObject(AuthManager)
        every { AuthManager.validateToken("good") } returns true
        every { AuthManager.validateToken(neq("good")) } returns false
    }

    @After
    fun teardown() {
        unmockkObject(AuthManager)
        unmockkObject(Preferences)
        Audit.override = null
        dir.deleteRecursively()
    }

    private fun Application.module() {
        install(ContentNegotiation) {
            val module = SerializersModule {
                @Suppress("UNCHECKED_CAST")
                contextual(Success::class as KClass<*>) { Success.serializer(AnySerializer) }
            }
            json(Json { serializersModule = module })
        }
        install(AuthPlugin)
        routing {
            route("/api") {
                get("/status") { call.respond(Success(data = mapOf("s" to "ok"))) }
                get("/device/env") { call.respond(Success(data = mapOf("env" to "test"))) }
                post("/device/act") { call.respond(Success(data = mapOf("acted" to true))) }
                get("/frida/stop") { call.respond(Success(data = mapOf("stopped" to true))) }
            }
        }
    }

    @Test
    fun `audited operations are state changes and frida lifecycle routes`() {
        assertTrue(isAuditedOperation("POST", "/api/device/act"))
        assertTrue(isAuditedOperation("DELETE", "/api/packages/x"))
        assertTrue(isAuditedOperation("GET", "/api/frida/start"))
        assertFalse(isAuditedOperation("GET", "/api/device/env"))
        assertFalse(isAuditedOperation("POST", "/pair"))
    }

    @Test
    fun `a denied request is recorded without its token`() = testApplication {
        application { module() }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/device/env") {
            header(HttpHeaders.Authorization, "Bearer not-the-token")
        }.status)
        val text = log.entries().joinToString("\n")
        assertTrue(text, text.contains("\"outcome\":\"denied-auth\""))
        assertTrue(text, text.contains("/api/device/env"))
        assertFalse(text, text.contains("not-the-token"))
    }

    @Test
    fun `a refused origin is recorded`() = testApplication {
        application { module() }
        client.get("/api/device/env") { header(HttpHeaders.Origin, "http://evil.example") }
        assertTrue(log.entries().joinToString("\n").contains("\"outcome\":\"denied-origin\""))
    }

    @Test
    fun `an authorized state change is recorded but a plain read is not`() = testApplication {
        application { module() }
        client.get("/api/device/env") { header(HttpHeaders.Authorization, "Bearer good") }
        assertEquals(0, log.entries().size)
        client.post("/api/device/act") { header(HttpHeaders.Authorization, "Bearer good") }
        client.get("/api/frida/stop") { header(HttpHeaders.Authorization, "Bearer good") }
        val text = log.entries().joinToString("\n")
        assertEquals(2, log.entries().size)
        assertTrue(text, text.contains("\"outcome\":\"allowed\""))
        assertFalse(text, text.contains("good"))
    }

    @Test
    fun `pairing failure, lockout, grant and revocation are recorded`() {
        // Real AuthManager behaviour, not the stubs above.
        unmockkObject(AuthManager)
        var now = 1_000L
        AuthManager.clock = { now }
        try {
            AuthManager.generatePin()
            val pin = storedPin
            assertEquals(null, AuthManager.pair("000000x"))
            repeat(AuthManager.MAX_PIN_FAILURES - 1) { AuthManager.pair("bad$it") }
            assertEquals(null, AuthManager.pair(pin)) // locked out: even the right PIN is refused
            now += AuthManager.LOCKOUT_MILLIS
            assertNotNull(AuthManager.pair(pin))
            AuthManager.regeneratePin()
            val text = log.entries().joinToString("\n")
            listOf("denied-wrong-pin", "lockout-started", "denied-locked-out", "granted", "auth.revoke")
                .forEach { assertTrue("missing $it in:\n$text", text.contains(it)) }
            assertFalse(text, text.contains(pin))
            assertFalse(text, text.contains(storedPin))
            assertFalse(text, text.contains(storedToken.ifEmpty { "<none>" }))
        } finally {
            AuthManager.clock = System::currentTimeMillis
        }
    }
}
