package com.azzahid.jezail

import com.azzahid.jezail.core.api.AuthPlugin
import com.azzahid.jezail.core.api.isRequestOriginAllowed
import com.azzahid.jezail.core.data.models.Failure
import com.azzahid.jezail.core.data.models.Success
import com.azzahid.jezail.core.utils.AnySerializer
import com.azzahid.jezail.features.managers.AuthManager
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.options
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.reflect.KClass

/** P0.3: foreign origins and DNS-rebinding hosts are refused by the production plugin. */
class OriginGuardTest {

    @Before
    fun setup() {
        mockkObject(AuthManager)
        every { AuthManager.validateToken("good") } returns true
        every { AuthManager.validateToken(neq("good")) } returns false
    }

    @After
    fun teardown() {
        unmockkObject(AuthManager)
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
                get("/status") { call.respond(Success(data = mapOf("status" to "ok"))) }
                get("/device/env") { call.respond(Success(data = mapOf("env" to "test"))) }
                post("/device/act") { call.respond(Success(data = mapOf("acted" to true))) }
            }
        }
    }

    @Test
    fun `no origin and a local host are allowed`() {
        assertTrue(isRequestOriginAllowed(null, "localhost:8080"))
        assertTrue(isRequestOriginAllowed(null, "127.0.0.1:8080"))
        assertTrue(isRequestOriginAllowed(null, "192.168.1.20:8080"))
        assertTrue(isRequestOriginAllowed(null, "[::1]:8080"))
    }

    @Test
    fun `same origin is allowed`() {
        assertTrue(isRequestOriginAllowed("http://localhost:8080", "localhost:8080"))
        assertTrue(isRequestOriginAllowed("http://192.168.1.20:8080", "192.168.1.20:8080"))
        assertTrue(isRequestOriginAllowed("HTTP://LOCALHOST:8080", "localhost:8080"))
    }

    @Test
    fun `a different origin is refused`() {
        assertFalse(isRequestOriginAllowed("http://evil.example", "localhost:8080"))
        assertFalse(isRequestOriginAllowed("http://localhost:9999", "localhost:8080"))
        assertFalse(isRequestOriginAllowed("http://127.0.0.1:8080", "localhost:8080"))
        assertFalse(isRequestOriginAllowed("null", "localhost:8080"))
        assertFalse(isRequestOriginAllowed("", "localhost:8080"))
    }

    @Test
    fun `a dns name as host is refused even when origin matches it (rebinding)`() {
        assertFalse(isRequestOriginAllowed("http://attacker.example:8080", "attacker.example:8080"))
        assertFalse(isRequestOriginAllowed(null, "attacker.example"))
        assertFalse(isRequestOriginAllowed(null, "localhost.attacker.example:8080"))
    }

    @Test
    fun `a missing host is accepted only without an origin`() {
        assertTrue(isRequestOriginAllowed(null, null))
        assertTrue(isRequestOriginAllowed(null, "  "))
        assertFalse(isRequestOriginAllowed("http://evil.example", null))
        assertFalse(isRequestOriginAllowed("http://localhost:8080", null))
    }

    @Test
    fun `foreign origin gets 403 before authentication even with a valid token`() = testApplication {
        application { module() }
        val response = client.get("/api/device/env") {
            header(HttpHeaders.Origin, "http://evil.example")
            header(HttpHeaders.Authorization, "Bearer good")
        }
        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `foreign origin cannot reach the status bypass either`() = testApplication {
        application { module() }
        val response = client.get("/api/status") { header(HttpHeaders.Origin, "http://evil.example") }
        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `cross-origin state-changing request is refused`() = testApplication {
        application { module() }
        val response = client.post("/api/device/act") {
            header(HttpHeaders.Origin, "http://evil.example")
            header(HttpHeaders.Authorization, "Bearer good")
        }
        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `cross-origin preflight is refused and carries no CORS grant`() = testApplication {
        application { module() }
        val response = client.options("/api/device/act") {
            header(HttpHeaders.Origin, "http://evil.example")
            header(HttpHeaders.AccessControlRequestMethod, "POST")
        }
        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(null, response.headers[HttpHeaders.AccessControlAllowOrigin])
    }

    @Test
    fun `a request without an origin still needs a token`() = testApplication {
        application { module() }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/device/env").status)
        val ok = client.get("/api/device/env") { header(HttpHeaders.Authorization, "Bearer good") }
        assertEquals(HttpStatusCode.OK, ok.status)
    }
}
