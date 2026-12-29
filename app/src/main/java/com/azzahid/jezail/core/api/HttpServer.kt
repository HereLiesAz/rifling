package com.azzahid.jezail.core.api

import android.os.Build
import android.util.Log
import com.azzahid.jezail.core.api.routes.adbRoutes
import com.azzahid.jezail.core.api.routes.appDataRoutes
import com.azzahid.jezail.core.api.routes.certificateRoutes
import com.azzahid.jezail.core.api.routes.deviceRoutes
import com.azzahid.jezail.core.api.routes.filesRoutes
import com.azzahid.jezail.core.api.routes.fridaRoutes
import com.azzahid.jezail.core.api.routes.intentRoutes
import com.azzahid.jezail.core.api.routes.mcpRoutes
import com.azzahid.jezail.core.api.routes.packageRoutes
import com.azzahid.jezail.core.data.models.AssetsResourceProvider
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.models.Failure
import com.azzahid.jezail.core.data.models.Success
import com.azzahid.jezail.core.data.models.respondAssetNoCache
import com.azzahid.jezail.core.utils.AnySerializer
import com.azzahid.jezail.core.utils.RoutingNodeSerializer
import com.azzahid.jezail.features.managers.AuthManager
import io.github.smiley4.ktoropenapi.OpenApi
import io.github.smiley4.ktoropenapi.get
import io.github.smiley4.ktoropenapi.openApi
import io.github.smiley4.ktorswaggerui.swaggerUI
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpStatusCode.Companion.BadRequest
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.InternalServerError
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.cio.CIOApplicationEngine.Configuration
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.origin
import io.ktor.server.websocket.WebSockets
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.modules.SerializersModule
import org.slf4j.event.Level
import kotlin.reflect.KClass


typealias CIOEmbeddedServer = EmbeddedServer<CIOApplicationEngine, Configuration>

private const val TAG = "HttpServer"

const val LOOPBACK_HOST = "127.0.0.1"
const val ALL_INTERFACES_HOST = "0.0.0.0"

/** Loopback unless LAN exposure was explicitly enabled. */
fun serverBindHost(exposeLan: Boolean): String =
    if (exposeLan) ALL_INTERFACES_HOST else LOOPBACK_HOST

/** Builds the server bound to [host]; the default is loopback so no caller exposes it by omission. */
fun buildServer(port: Int, host: String = LOOPBACK_HOST, tls: TlsMaterial? = null): CIOEmbeddedServer {
    // Off the device itself the bridge speaks HTTPS only: plain HTTP is never offered on the network.
    require(host == LOOPBACK_HOST || tls != null) { "Network access needs TLS" }
    if (tls == null) {
        return embeddedServer(CIO, host = host, port = port) {
            configureServer()
            configureRouting()
        }
    }
    return embeddedServer(
        CIO,
        configure = {
            sslConnector(tls.keyStore, tls.alias, { tls.password }, { tls.password }) {
                this.host = host
                this.port = port
            }
        },
    ) {
        configureServer()
        configureRouting()
    }
}

/** Exact paths reachable without a token: the pairing endpoint and liveness. Everything else needs one. */
internal val authBypassPaths = setOf("/pair", "/api/status")

private val ipv4Literal = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

/**
 * Whether a request's `Origin` and `Host` headers are acceptable.
 *
 * A present `Host` must name an IP literal or `localhost`: a DNS name means the request reached the device
 * through a hostname the page controls (DNS rebinding). A browser-supplied `Origin` must equal the
 * `Host` (same origin); the server serves its own UI, so cross-origin access is not offered. Clients
 * that send no `Origin` (curl, scripts) pass this check and still need a token.
 */
internal fun isRequestOriginAllowed(origin: String?, host: String?): Boolean {
    val authority = host?.trim()?.lowercase().orEmpty()
    // No Host header: not a browser (browsers always send one). Fine without an Origin, refused with one.
    if (authority.isEmpty()) return origin == null
    val hostName = if (authority.startsWith("[")) authority.substringBefore("]") + "]"
    else authority.substringBefore(":")
    val literal = hostName == "localhost" || hostName.startsWith("[") || ipv4Literal.matches(hostName)
    if (!literal) return false
    if (origin == null) return true
    if (!origin.contains("://")) return false
    return origin.trim().lowercase().substringAfter("://") == authority
}

/** Allowed requests that are audited: every state-changing call and the explicit Frida lifecycle routes. */
internal fun isAuditedOperation(method: String, path: String): Boolean =
    path.startsWith("/api/") && (method != "GET" || path in auditedGetPaths || auditedGetPrefixes.any { path.startsWith(it) })

/** Reads of another app's private data and of the file system are privileged too: they are audited like writes. */
private val auditedGetPrefixes = listOf("/api/files", "/api/appdata", "/api/keys", "/api/certs", "/api/clipboard")

private val auditedGetPaths = setOf("/api/frida/start", "/api/frida/stop", "/api/frida/install", "/api/frida/update")

internal val AuthPlugin = createApplicationPlugin(name = "AuthPlugin") {
    onCall { call ->
        val path = call.request.path()
        val method = call.request.httpMethod.value
        val peer = call.request.origin.remoteAddress
        if (!isRequestOriginAllowed(
                call.request.headers[HttpHeaders.Origin], call.request.headers[HttpHeaders.Host]
            )
        ) {
            Audit.record("http.request", "denied-origin", mapOf("method" to method, "path" to path, "peer" to peer))
            call.respond(HttpStatusCode.Forbidden, Failure(error = "Forbidden origin"))
            return@onCall
        }
        if (path in authBypassPaths) return@onCall

        val authHeader = call.request.headers[HttpHeaders.Authorization]
        val bearerToken = authHeader?.removePrefix("Bearer ")?.trim()
        val cookieToken = call.request.cookies["jezail_token"]
        val authorized = (bearerToken != null && AuthManager.validateToken(bearerToken)) ||
            (cookieToken != null && AuthManager.validateToken(cookieToken))
        if (authorized) {
            if (isAuditedOperation(method, path)) {
                Audit.record("http.request", "allowed", mapOf("method" to method, "path" to path, "peer" to peer))
            }
            return@onCall
        }

        Audit.record("http.request", "denied-auth", mapOf("method" to method, "path" to path, "peer" to peer))
        if (path.startsWith("/api/")) {
            call.respond(HttpStatusCode.Unauthorized, Failure(error = "Unauthorized"))
        } else {
            call.respondRedirect("/pair")
        }
    }
}

/** Pairing request failures that return before AuthManager.pair still belong in the audit trail. */
internal fun auditMalformedPairingAttempt(reason: String) =
    Audit.record("auth.pair", "denied-malformed", mapOf("reason" to reason))

internal fun auditLockedOutPairingAttempt() =
    Audit.record("auth.pair", "denied-locked-out")

fun Application.configureRouting() {
    val webFiles = AssetsResourceProvider("web")
    val refridaFiles = AssetsResourceProvider("refrida")
    val pairFiles = AssetsResourceProvider("pair")
    val mirrorFiles = AssetsResourceProvider("mirror")
    val terminalFiles = AssetsResourceProvider("terminal")

    install(AuthPlugin)

    routing {
        get("/pair") {
            val resource = pairFiles.getResource("index.html")
            if (resource != null) call.respondAssetNoCache(resource)
            else call.respond(NotFound, Failure(error = "Pairing page not found"))
        }

        post("/pair") {
            val body = runCatching {
                Json.parseToJsonElement(call.receiveText()).jsonObject
            }.getOrNull()
            val pin = (body?.get("pin") as? kotlinx.serialization.json.JsonPrimitive)
                ?.takeIf { it.isString }?.content
            if (pin == null) {
                auditMalformedPairingAttempt(if (body == null) "invalid_json" else "missing_or_non_string_pin")
                call.respond(BadRequest, Failure(error = "Missing pin"))
                return@post
            }
            val peer = call.request.origin.remoteHost
            if (AuthManager.isLockedOut(peer)) {
                auditLockedOutPairingAttempt()
                call.respond(HttpStatusCode.TooManyRequests, Failure(error = "Too many attempts; try again later"))
                return@post
            }
            val token = AuthManager.pair(pin, peer)
            if (token != null) {
                call.response.cookies.append(
                    Cookie(
                        "jezail_token", token, path = "/", httpOnly = true,
                        secure = call.request.origin.scheme == "https", extensions = mapOf("SameSite" to "Strict"),
                    )
                )
                call.respond(Success(data = mapOf("token" to token)))
            } else {
                call.respond(Forbidden, Failure(error = "Invalid PIN"))
            }
        }

        route("/api") {
            get("/status", {
                description = "Checks the health/status of the API"
            }) {
                call.respond(
                    Success(
                        data = mapOf(
                            "status" to "ok",
                        )
                    )
                )
            }

            route("json") {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    openApi()
                } else {
                    get {
                        call.respondText(
                            "OpenAPI documentation requires Android 12 (API 31) or higher",
                            status = HttpStatusCode.NotImplemented
                        )
                    }
                }
            }

            route("/swagger") {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    swaggerUI("/api/json")
                } else {
                    get {
                        call.respondText(
                            "Swagger UI requires Android 12 (API 31) or higher",
                            status = HttpStatusCode.NotImplemented
                        )
                    }
                }
            }

            adbRoutes()
            fridaRoutes()
            deviceRoutes()
            packageRoutes()
            filesRoutes()
            certificateRoutes()
            intentRoutes()
            appDataRoutes()
            mcpRoutes()
        }

        get("/mirror") {
            call.respondRedirect("/mirror/index.html", permanent = false)
        }

        get("/mirror/{file...}") {
            val path = call.parameters.getAll("file")?.joinToString("/")
                ?: return@get call.respond(NotFound)
            val resource = mirrorFiles.getResource(path)
            if (resource != null) call.respondAssetNoCache(resource)
            else call.respond(NotFound)
        }

        get("/terminal") {
            call.respondRedirect("/terminal/index.html", permanent = false)
        }

        get("/terminal/{file...}") {
            val path = call.parameters.getAll("file")?.joinToString("/")
                ?: return@get call.respond(NotFound)
            val resource = terminalFiles.getResource(path)
            if (resource != null) call.respondAssetNoCache(resource)
            else call.respond(NotFound)
        }

        get("/refrida") {
            call.respondRedirect("/refrida/index.html", permanent = false)
        }

        get("/refrida/{file...}") {
            val path = call.parameters.getAll("file")?.joinToString("/")
                ?: return@get call.respond(NotFound)
            val resource = refridaFiles.getResource(path)
            if (resource != null) call.respondAssetNoCache(resource)
            else call.respond(NotFound)
        }

        get {
            call.respondRedirect("/index.html", permanent = false)
        }

        get("/{file...}") {
            val path = call.parameters.getAll("file")?.joinToString("/")
                ?: return@get call.respond(NotFound)
            val resource = webFiles.getResource(path)
            if (resource != null) call.respondAssetNoCache(resource)
            else call.respond(NotFound)
        }
    }
}


fun Application.configureServer() {

    install(WebSockets)

    // No CORS: the UI is served from this origin, and AuthPlugin rejects any foreign Origin or non-IP Host.

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        install(OpenApi)
    }

    install(StatusPages) {
        exception<IllegalArgumentException> { call, cause ->
            call.respond(BadRequest, Failure(error = cause.message ?: "Invalid request"))
            Log.w(
                TAG,
                "Bad Request (400) - IllegalArgumentException: ${call.request.httpMethod.value} ${call.request.path()} - ${cause.message}",
                cause
            )
        }

        exception<IllegalStateException> { call, cause ->
            call.respond(
                Conflict,
                Failure(error = cause.message ?: "Request could not be completed")
            )
            Log.e(
                TAG,
                "Conflict (409) - IllegalStateException: ${call.request.httpMethod.value} ${call.request.path()} - ${cause.message}",
                cause
            )
        }

        exception<IllegalAccessException> { call, cause ->
            call.respond(Forbidden, Failure(error = cause.message ?: "Access denied"))
            Log.w(
                TAG,
                "Forbidden (403) - IllegalAccessException: ${call.request.httpMethod.value} ${call.request.path()} - ${cause.message}",
                cause
            )
        }

        exception<SecurityException> { call, cause ->
            call.respond(Forbidden, Failure(error = cause.message ?: "Security error"))
            Log.w(
                TAG,
                "Forbidden (403) - SecurityException: ${call.request.httpMethod.value} ${call.request.path()} - ${cause.message}",
                cause
            )
        }

        exception<Throwable> { call, cause ->
            // Details stay in logcat; clients never receive exception types, messages or stack frames.
            call.respond(InternalServerError, Failure(error = "Internal server error"))
            Log.e(
                TAG,
                "Internal Server Error (500): ${call.request.httpMethod.value} ${call.request.path()}",
                cause
            )
        }

        status(BadRequest) { call, status ->
            Log.w(TAG, "Bad Request (400): ${call.request.httpMethod.value} ${call.request.path()}")
            call.respond(status, Failure(error = "Bad Request"))
        }

        status(NotFound) { call, status ->
            Log.w(TAG, "Not Found (404): ${call.request.httpMethod.value} ${call.request.path()}")
            call.respond(status, Failure(error = "404"))
        }
    }

    install(ContentNegotiation) {

        val module = SerializersModule {

            contextual(Success::class as KClass<*>) {
                Success.serializer(AnySerializer)
            }

            contextual(io.ktor.server.routing.RoutingNode::class, RoutingNodeSerializer)
        }
        json(Json {
            prettyPrint = true
            isLenient = true
            ignoreUnknownKeys = true
            serializersModule = module
        })
    }

    install(CallLogging) {
        level = Level.INFO
        filter { call ->
            call.request.path().startsWith("/api")
        }
        format { call ->
            val userAgent = call.request.headers["User-Agent"] ?: "unknown"
            "Method: ${call.request.httpMethod.value}, Path: ${call.request.path()}, User-Agent: $userAgent"
        }
    }
}


