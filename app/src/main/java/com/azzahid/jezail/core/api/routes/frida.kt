package com.azzahid.jezail.core.api.routes

import com.azzahid.jezail.JezailApp
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.data.models.Failure
import com.azzahid.jezail.core.data.models.Success
import com.azzahid.jezail.features.managers.FridaCommands
import com.azzahid.jezail.features.managers.FridaManager
import io.github.smiley4.ktoropenapi.get
import io.github.smiley4.ktoropenapi.post
import io.github.smiley4.ktoropenapi.route
import io.ktor.http.HttpStatusCode.Companion.ServiceUnavailable
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Serialises Frida start, stop and install, whether the request comes from the bridge or from the app's own screen. */
internal val fridaRouteMutex = Mutex()

fun Route.fridaRoutes() {
    route("/frida", {
        description = "Frida dynamic instrumentation toolkit management endpoints"
    }) {

        get("/status", {
            description = "Get the current status of the Frida server"
        }) {
            fridaRouteMutex.withLock {
                call.respond(Success(data = FridaManager.getStatus()))
            }
        }

        get("/info", {
            description = "Get Frida installation and version information"
        }) {
            fridaRouteMutex.withLock {
                call.respond(Success(data = FridaManager.getInfo()))
            }
        }

        // State-changing lifecycle calls are POST. GET stays registered only because the pinned web UI release
        // (jezail_ui v1.0.5, which also drives Refrida) still calls these four paths with GET; GET is still
        // behind the token, the origin/Host guard and the SameSite=Strict cookie. Remove GET when the UI moves.
        lifecycle("/start", "Start the Frida server", fridaRouteMutex, withPort = true) {
            val raw = call.request.queryParameters["port"]
            val port = raw?.let { requireNotNull(it.toIntOrNull()) { "port must be an integer" } }
            FridaManager.start(port)
            call.respond(Success(data = "Frida server started"))
        }

        lifecycle("/stop", "Stop the Frida server", fridaRouteMutex) {
            check(FridaManager.stop()) { "Frida server did not stop" }
            call.respond(Success(data = "Frida server stopped"))
        }

        lifecycle("/install", "Install the pinned Frida build on the device", fridaRouteMutex) {
            runCatching {
                FridaManager.install(JezailApp.appContext)
                call.respond(Success(data = FridaManager.getCurrentVersion()))
            }.onFailure {
                call.respond(
                    status = ServiceUnavailable, Failure(error = it.message ?: "Unknown error")
                )
            }
        }

        lifecycle("/update", "Reinstall the pinned Frida build", fridaRouteMutex) {
            FridaManager.updateToLatest(JezailApp.appContext)
            call.respond(Success(data = FridaManager.getCurrentVersion()))
        }

        get("/config", {
            description = "Get Frida server configuration"
        }) {
            call.respond(Success(mapOf(
                "port" to Preferences.fridaPort,
                "binaryName" to Preferences.fridaBinaryName
            )))
        }

        post("/config", {
            description = "Update Frida server configuration"
            request {
                body<String> { description = "JSON with 'port' (int) and/or 'binaryName' (string)" }
            }
        }) {
            val body = Json.parseToJsonElement(call.receiveText()).jsonObject
            body["port"]?.jsonPrimitive?.let {
                Preferences.fridaPort = FridaCommands.requireValidPort(
                    requireNotNull(it.intOrNull) { "port must be an integer" }
                )
            }
            body["binaryName"]?.jsonPrimitive?.content?.let {
                Preferences.fridaBinaryName = FridaCommands.requireValidBinaryName(it)
            }
            call.respond(Success(mapOf(
                "port" to Preferences.fridaPort,
                "binaryName" to Preferences.fridaBinaryName
            )))
        }
    }
}

/** Registers a lifecycle action as POST and, for the pinned web UI, as GET; both run the same handler under [mutex]. */
private fun Route.lifecycle(
    path: String,
    summary: String,
    mutex: Mutex,
    withPort: Boolean = false,
    action: suspend RoutingContext.() -> Unit,
) {
    post(path, {
        description = summary
        if (withPort) request {
            queryParameter<Int>("port") {
                description = "Port to listen on (defaults to configured port)"
                required = false
            }
        }
    }) { mutex.withLock { action() } }
    get(path, {
        description = summary
        if (withPort) request {
            queryParameter<Int>("port") {
                description = "Port to listen on (defaults to configured port)"
                required = false
            }
        }
    }) { mutex.withLock { action() } }
}
