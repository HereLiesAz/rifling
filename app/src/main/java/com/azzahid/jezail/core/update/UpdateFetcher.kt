package com.azzahid.jezail.core.update

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fetches the release list. One HTTPS GET to the project's own GitHub API address, no redirects, short timeouts, a body capped at
 * [UpdateCheck.MAX_RESPONSE_BYTES], and a generic user agent: nothing about the device or the user is sent.
 */
object UpdateFetcher {
    /** Blocking; call off the main thread. Throws [IOException] for anything but a complete 200 response. */
    fun fetch(address: String = UpdateCheck.RELEASES_URL): String {
        require(address.startsWith("https://api.github.com/repos/HereLiesAz/rifling/")) { "Unexpected update address" }
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Rifling-update-check")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("The release list answered $code")
            connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (out.size() + n > UpdateCheck.MAX_RESPONSE_BYTES) throw IOException("The release list is too large")
                    out.write(buffer, 0, n)
                }
                return out.toString(Charsets.UTF_8.name())
            }
        } finally {
            connection.disconnect()
        }
    }
}
