package com.azzahid.jezail.core.services

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import java.net.BindException

/** What the HTTP server service says about itself. No Android types, so the claim can be tested. */
sealed interface ServerState {
    data object Stopped : ServerState
    data object Starting : ServerState

    /** Listening on [bindHost]:[port]. */
    data class Running(val bindHost: String, val port: Int) : ServerState

    /** It could not start. [reason] is a sentence for the user: it stays until the next start. */
    data class Failed(val reason: String) : ServerState
}

/** One statement by the service. [seq] rises with every statement, so a reader can tell a report from before its request from one after it. */
data class ServerReport(val seq: Long, val state: ServerState)

/**
 * The service's voice: it publishes here, anything in the process (the Bridge screen's repository) reads [report]. Replaces the binder,
 * whose `getServerStatus()` answered with a default port when the server was stopped and so overwrote the saved port in the UI.
 */
class ServerReportBoard {
    private val current = MutableStateFlow(ServerReport(0, ServerState.Stopped))
    val report: StateFlow<ServerReport> = current.asStateFlow()

    fun publish(state: ServerState): ServerReport = current.updateAndGet { ServerReport(it.seq + 1, state) }
}

/** The sentence a user reads when the server could not start. */
object StartFailure {
    private val inUse = listOf("address already in use", "eaddrinuse")
    private val denied = listOf("permission denied", "eacces")

    fun reason(error: Throwable, port: Int): String {
        val chain = generateSequence(error) { it.cause }.take(8).toList()
        val text = chain.joinToString(" ") { it.message.orEmpty() }.lowercase()
        return when {
            inUse.any { it in text } ->
                "Port $port is already in use. Choose another port, or stop whatever is using it."
            denied.any { it in text } ->
                "Android does not let this app listen on port $port. Choose a port from 1024 up."
            chain.any { it is BindException } ->
                "The bridge could not listen on port $port: ${chain.last().message ?: "bind failed"}."
            else -> "The bridge could not start: ${chain.last().message ?: chain.last()::class.simpleName ?: "unknown error"}."
        }
    }
}
