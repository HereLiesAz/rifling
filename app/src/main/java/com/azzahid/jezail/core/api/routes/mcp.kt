package com.azzahid.jezail.core.api.routes

import android.app.Application
import com.azzahid.jezail.JezailApp
import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.ArchiveEntry
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.services.DiagnosticRecorder
import com.azzahid.jezail.features.managers.AuthManager
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

/** Fail closed even when the existing REST API's optional authentication is disabled. */
internal object McpAccess {
    private val loopback = setOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "::ffff:127.0.0.1", "localhost")
    private val host = Regex("(?:localhost|127\\.0\\.0\\.1|\\[::1\\])(?::[0-9]{1,5})?", RegexOption.IGNORE_CASE)

    /** Use the actual peer, never forwarding headers. Browser origins are not supported. */
    fun local(peer: String, address: String, authority: String?, origin: String?): Boolean =
        peer in loopback && address in loopback && authority != null && host.matches(authority) && origin == null

    /** Cookies, empty values and non-Bearer authorization are not accepted for MCP. */
    fun bearer(header: String?): String? =
        header?.takeIf { it.startsWith("Bearer ") }?.substring(7)
            ?.takeIf { it.isNotBlank() && it.length <= 128 && it.none(Char::isWhitespace) }
}

/** Where the MCP routes read evidence from; replaceable so the routes can be tested without the Android recorder. */
internal interface McpEvidenceSource {
    /** The explicitly exported, checkpointed, completed report, or null. */
    suspend fun exported(): DiagnosticSession?
    suspend fun archived(id: String): DiagnosticSession?
    suspend fun archiveEntries(): List<ArchiveEntry>
}

/** Production source: the process-wide recorder, created on Main as before, archive reads on IO. */
internal object RecorderEvidence : McpEvidenceSource {
    private suspend fun recorder() = withContext(Dispatchers.Main.immediate) {
        DiagnosticRecorder.get(JezailApp.appContext as Application)
    }
    override suspend fun exported() = withContext(Dispatchers.Main.immediate) { recorder().exportedSnapshot() }
    override suspend fun archived(id: String) = recorder().let { r -> withContext(Dispatchers.IO) { r.loadArchivedSession(id) } }
    override suspend fun archiveEntries() = recorder().let { r -> withContext(Dispatchers.IO) { r.archivedEntries() } }
}

/** JSON-only Streamable HTTP transport; no SSE stream or session state is allocated. */
internal fun Route.mcpRoutes(
    evidence: McpEvidenceSource = RecorderEvidence,
    maxResponseBytes: Int = 512 * 1024,
) {
    val concurrency = Semaphore(2)
    route("/mcp") {
        post {
            if (!call.authorizeMcp()) return@post
            if (call.request.headers["MCP-Protocol-Version"]?.let { it != McpDiagnosticProtocol.VERSION } == true) {
                call.respond(HttpStatusCode.BadRequest)
                return@post
            }
            if (call.request.headers[HttpHeaders.ContentType]?.substringBefore(';')?.trim()
                    ?.equals("application/json", ignoreCase = true) != true) {
                call.respond(HttpStatusCode.UnsupportedMediaType)
                return@post
            }
            if (!concurrency.tryAcquire()) {
                call.respond(HttpStatusCode.TooManyRequests)
                return@post
            }
            try {
                val body = withTimeoutOrNull(5000) { call.readMcpBody() }
                if (body == null) {
                    call.respond(HttpStatusCode.RequestTimeout)
                    return@post
                }
                val response = withContext(Dispatchers.Default) {
                    McpDiagnosticProtocol.handle(
                        body,
                        loadReport = { evidence.exported() },
                        loadArchived = { id -> evidence.archived(id) },
                        listArchived = { evidence.archiveEntries() },
                    )
                }
                // A PIN/token rotation or disabling authentication invalidates in-flight responses.
                if (!call.authorizeMcp()) return@post
                if (response == null) {
                    call.respond(HttpStatusCode.Accepted)
                } else {
                    val text = response.toString()
                    if (text.toByteArray(Charsets.UTF_8).size > maxResponseBytes) {
                        call.respond(HttpStatusCode.PayloadTooLarge)
                    } else call.respondText(text, ContentType.Application.Json)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                call.respond(HttpStatusCode.BadRequest)
            } catch (_: Exception) {
                call.respond(HttpStatusCode.InternalServerError)
            } finally {
                concurrency.release()
            }
        }
        get { if (call.authorizeMcp()) call.respond(HttpStatusCode.MethodNotAllowed) }
        delete { if (call.authorizeMcp()) call.respond(HttpStatusCode.MethodNotAllowed) }
    }
}

/** Authenticate each request, including reads and notifications, without creating a new token. */
private suspend fun ApplicationCall.authorizeMcp(): Boolean {
    if (!McpAccess.local(request.local.remoteAddress, request.local.localAddress,
            request.headers[HttpHeaders.Host], request.headers[HttpHeaders.Origin])) {
        respond(HttpStatusCode.Forbidden)
        return false
    }
    val token = McpAccess.bearer(request.headers[HttpHeaders.Authorization])
    if (!AuthManager.isEnabled() || token == null || !AuthManager.validateToken(token)) {
        respond(HttpStatusCode.Unauthorized)
        return false
    }
    return true
}

/** Bound streamed request bytes independently of the client's Content-Length. */
private suspend fun ApplicationCall.readMcpBody(): String {
    val input = receiveChannel()
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val count = input.readAvailable(buffer, 0, buffer.size)
        if (count < 0) break
        require(count <= 16 * 1024 - out.size()) { "Request too large" }
        if (count > 0) out.write(buffer, 0, count)
    }
    return out.toString(Charsets.UTF_8.name())
}
