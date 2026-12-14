package com.azzahid.jezail

import android.util.Log
import com.azzahid.jezail.core.api.configureServer
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Drives the real `configureServer()` (StatusPages, ContentNegotiation, WebSockets, CallLogging) rather than a
 * copy of it, so a change to the error mapping is caught here. P0.6 c: a failing handler must never leak
 * exception types, messages or stack frames to the client.
 */
class ServerErrorResponsesTest {

    private val leak = "leaked-detail-/data/data/app/files/key.pem"

    @Before
    fun silenceAndroidLog() {
        // android.util.Log is a stub on the JVM unit-test classpath; the handlers log failures to logcat.
        mockkStatic(Log::class)
        every { Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
    }

    @After
    fun restoreAndroidLog() {
        unmockkStatic(Log::class)
    }

    private fun error(body: String) = Json.parseToJsonElement(body).jsonObject["error"]!!.jsonPrimitive.content

    @Test
    fun unexpectedFailureIsAGenericFiveHundredWithNoDetail() = testApplication {
        application {
            configureServer()
            routing { get("/boom") { throw RuntimeException(leak, IllegalStateException("inner $leak")) } }
        }
        val response = client.get("/boom")
        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.InternalServerError, response.status)
        assertEquals("Internal server error", error(body))
        for (forbidden in listOf(leak, "leaked-detail", "RuntimeException", "IllegalStateException", "java.lang",
            "com.azzahid", "\tat ", "stackTrace", "cause")) {
            assertFalse("body leaked '$forbidden': $body", body.contains(forbidden))
        }
    }

    @Test
    fun errorSubclassesAndCheckedLikeFailuresAreAlsoGeneric() = testApplication {
        application {
            configureServer()
            routing {
                get("/oom") { throw StackOverflowError(leak) }
                get("/npe") { throw NullPointerException(leak) }
            }
        }
        for (path in listOf("/oom", "/npe")) {
            val response = client.get(path)
            val body = response.bodyAsText()
            assertEquals(path, HttpStatusCode.InternalServerError, response.status)
            assertEquals(path, "Internal server error", error(body))
            assertFalse(path + ": " + body, body.contains("leaked-detail"))
        }
    }

    @Test
    fun domainExceptionsKeepTheirDocumentedStatusCodes() = testApplication {
        application {
            configureServer()
            routing {
                get("/bad") { throw IllegalArgumentException("bad input") }
                get("/conflict") { throw IllegalStateException("not running") }
                get("/denied") { throw SecurityException("not allowed") }
                get("/access") { throw IllegalAccessException("no access") }
            }
        }
        assertEquals(HttpStatusCode.BadRequest to "bad input", client.get("/bad").let { it.status to error(it.bodyAsText()) })
        assertEquals(HttpStatusCode.Conflict to "not running", client.get("/conflict").let { it.status to error(it.bodyAsText()) })
        assertEquals(HttpStatusCode.Forbidden to "not allowed", client.get("/denied").let { it.status to error(it.bodyAsText()) })
        assertEquals(HttpStatusCode.Forbidden to "no access", client.get("/access").let { it.status to error(it.bodyAsText()) })
    }

    @Test
    fun unknownRoutesReturnTheFixedNotFoundBody() = testApplication {
        application { configureServer() }
        val response = client.get("/nope")
        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals("404", error(response.bodyAsText()))
        assertTrue(response.bodyAsText().length < 100)
    }
}
