package com.azzahid.jezail

import com.azzahid.jezail.core.api.routes.McpEvidenceSource
import com.azzahid.jezail.core.api.routes.mcpRoutes
import com.azzahid.jezail.core.data.ArchiveEntry
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.features.managers.AuthManager
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * P4.4: the MCP routes behind their own access rules, with a fake evidence source instead of the Android recorder:
 * credentials, origin, content type, size caps, the two-request concurrency limit, and a token revoked mid-request.
 */
class McpRoutesTest {
    private var validToken = "good-token"

    @Before
    fun setup() {
        mockkObject(AuthManager)
        every { AuthManager.validateToken(any()) } answers { firstArg<String>() == validToken }
    }

    @After
    fun teardown() {
        unmockkObject(AuthManager)
    }

    private val session = DiagnosticSession("fixture.app", 1234,
        samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING)), stopped = true)

    private class Fake(var exported: suspend () -> DiagnosticSession? = { null }) : McpEvidenceSource {
        override suspend fun exported() = exported.invoke()
        override suspend fun archived(id: String): DiagnosticSession? = null
        override suspend fun archiveEntries(): List<ArchiveEntry> = emptyList()
    }

    private val summary = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_summary","arguments":{}}}"""
    private val list = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""

    private fun io.ktor.server.testing.ApplicationTestBuilder.mount(evidence: McpEvidenceSource, maxResponseBytes: Int = 512 * 1024) {
        application { routing { route("/api") { mcpRoutes(evidence, maxResponseBytes) } } }
    }

    private suspend fun HttpClient.rpc(
        body: String, token: String? = validToken, host: String? = "localhost:8080", origin: String? = null,
        type: ContentType? = ContentType.Application.Json, protocol: String? = null,
    ): HttpResponse = post("/api/mcp") {
        if (host != null) header(HttpHeaders.Host, host)
        if (origin != null) header(HttpHeaders.Origin, origin)
        if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
        if (protocol != null) header("MCP-Protocol-Version", protocol)
        if (type != null) contentType(type)
        setBody(body)
    }

    @Test fun `a valid request reaches the protocol and returns the exported report`() = testApplication {
        mount(Fake { session })
        val response = client.rpc(summary)
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("fixture.app"))
    }

    @Test fun `with nothing exported the summary says unavailable`() = testApplication {
        mount(Fake { null })
        val text = client.rpc(summary).bodyAsText()
        assertTrue(text, text.contains("\\\"available\\\":false"))
        assertFalse(text, text.contains("fixture.app"))
    }

    @Test fun `a missing or wrong token is refused before anything is read`() = testApplication {
        mount(Fake { error("evidence must not be read without a token") })
        assertEquals(HttpStatusCode.Unauthorized, client.rpc(summary, token = null).status)
        assertEquals(HttpStatusCode.Unauthorized, client.rpc(summary, token = "wrong").status)
        assertEquals(HttpStatusCode.Unauthorized, client.rpc(summary, token = "").status)
    }

    @Test fun `a browser origin or a foreign host is refused even with a valid token`() = testApplication {
        mount(Fake { error("evidence must not be read") })
        assertEquals(HttpStatusCode.Forbidden, client.rpc(summary, origin = "https://evil.example").status)
        assertEquals(HttpStatusCode.Forbidden, client.rpc(summary, host = "evil.example").status)
        assertEquals(HttpStatusCode.Forbidden, client.rpc(summary, host = "localhost.evil.example").status)
        assertEquals(HttpStatusCode.Forbidden, client.rpc(summary, host = null).status)
    }

    @Test fun `wrong content type and unknown protocol versions are rejected`() = testApplication {
        mount(Fake { session })
        assertEquals(HttpStatusCode.UnsupportedMediaType, client.rpc(summary, type = ContentType.Text.Plain).status)
        assertEquals(HttpStatusCode.UnsupportedMediaType, client.rpc(summary, type = null).status)
        assertEquals(HttpStatusCode.BadRequest, client.rpc(summary, protocol = "1999-01-01").status)
    }

    @Test fun `a request body over the cap is refused`() = testApplication {
        mount(Fake { session })
        val big = list.dropLast(1) + ",\"pad\":\"" + "x".repeat(17 * 1024) + "\"}"
        assertEquals(HttpStatusCode.BadRequest, client.rpc(big).status)
    }

    @Test fun `a response over the cap is refused instead of truncated`() = testApplication {
        mount(Fake { session }, maxResponseBytes = 100)
        assertEquals(HttpStatusCode.PayloadTooLarge, client.rpc(summary).status)
    }

    @Test fun `get and delete are not allowed and still need a token`() = testApplication {
        mount(Fake { session })
        assertEquals(HttpStatusCode.MethodNotAllowed, client.get("/api/mcp") {
            header(HttpHeaders.Host, "localhost:8080"); header(HttpHeaders.Authorization, "Bearer $validToken")
        }.status)
        assertEquals(HttpStatusCode.MethodNotAllowed, client.delete("/api/mcp") {
            header(HttpHeaders.Host, "localhost:8080"); header(HttpHeaders.Authorization, "Bearer $validToken")
        }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/mcp") { header(HttpHeaders.Host, "localhost:8080") }.status)
    }

    @Test fun `a third concurrent request is told to retry later and the first two still complete`() = testApplication {
        val gate = CompletableDeferred<Unit>()
        val entered = AtomicInteger()
        mount(Fake { entered.incrementAndGet(); gate.await(); session })
        coroutineScope {
            val a = async { client.rpc(summary) }
            val b = async { client.rpc(summary) }
            withTimeout(10_000) { while (entered.get() < 2) delay(10) }
            assertEquals(HttpStatusCode.TooManyRequests, client.rpc(summary).status)
            gate.complete(Unit)
            assertEquals(HttpStatusCode.OK, a.await().status)
            assertEquals(HttpStatusCode.OK, b.await().status)
        }
        // The slots are released: a later request succeeds again.
        assertEquals(HttpStatusCode.OK, client.rpc(summary).status)
    }

    @Test fun `a token revoked while the request is running gets no evidence`() = testApplication {
        mount(Fake { validToken = "rotated"; session })
        val response = client.rpc(summary)
        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertFalse(response.bodyAsText().contains("fixture.app"))
    }
}
