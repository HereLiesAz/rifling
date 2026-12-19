package com.azzahid.jezail.core.services

import com.azzahid.jezail.core.api.ALL_INTERFACES_HOST
import com.azzahid.jezail.core.data.models.ServerStatus

/**
 * What the UI and the notification tell the user about where the server listens. Pure so the claim can be tested:
 * the device IP is shown only when the server is bound to all interfaces, otherwise the real (loopback) bind
 * address is shown, so the notification can never imply LAN reachability that does not exist.
 */
object ServerAddress {
    /** [deviceIp] is only evaluated when the server is bound to all interfaces. */
    fun reachable(bindHost: String, deviceIp: () -> String): String =
        if (bindHost == ALL_INTERFACES_HOST) deviceIp() else bindHost

    /** The network is only ever served over TLS; the device itself over plain HTTP. */
    fun scheme(bindHost: String): String = if (bindHost == ALL_INTERFACES_HOST) "https" else "http"

    fun notificationText(running: Boolean, bindHost: String, port: Int, deviceIp: () -> String): String =
        if (running) "${reachable(bindHost, deviceIp)}:$port" else "Stopped"

    fun status(running: Boolean, bindHost: String, port: Int, deviceIp: () -> String): ServerStatus {
        val address = reachable(bindHost, deviceIp)
        return ServerStatus(
            isRunning = running,
            port = port,
            ipAddress = address,
            url = if (running) "${scheme(bindHost)}://$address:$port" else null
        )
    }
}
