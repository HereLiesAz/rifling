package com.azzahid.jezail.core.utils

import com.google.gson.Gson
import io.ktor.server.routing.RoutingNode
import io.ktor.server.routing.path
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encoding.encodeStructure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL

fun RoutingNode.toFlattenedList(): List<RoutingNode> {
    val result = mutableListOf<RoutingNode>()
    val stack = ArrayDeque(children)

    while (stack.isNotEmpty()) {
        val node = stack.removeFirst()
        result.add(node)
        stack.addAll(0, node.children)
    }

    return result
}


object RoutingNodeSerializer : KSerializer<RoutingNode> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("RoutingNode") {
        element<String>("path")
    }

    override fun serialize(encoder: Encoder, value: RoutingNode) {
        encoder.encodeStructure(descriptor) {
            encodeStringElement(descriptor, 0, value.path.ifEmpty { "/" })
        }
    }

    override fun deserialize(decoder: Decoder): RoutingNode {
        throw NotImplementedError("Deserialization is not implemented for RoutingNode")
    }
}

object AnySerializer : KSerializer<Any> {
    private val gson = Gson()
    private val jsonElementSerializer = JsonElement.serializer()
    override val descriptor = jsonElementSerializer.descriptor

    override fun serialize(encoder: Encoder, value: Any) {
        val jsonString = gson.toJson(value)
        val jsonElement = Json.parseToJsonElement(jsonString)
        jsonElementSerializer.serialize(encoder, jsonElement)
    }

    override fun deserialize(decoder: Decoder): Map<String, Any> {
        throw NotImplementedError("Deserialization is not implemented for MapStringAny")
    }
}


fun getLocalIpAddress(): String = try {
    NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { it.inetAddresses.toList() }
        .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
        ?.hostAddress ?: "127.0.0.1"
} catch (_: Exception) {
    "127.0.0.1"
}

/**
 * Downloads [url] to [to]. When [maxBytes] is set, a larger declared or actual size aborts the download
 * and deletes the partial file. [onProgress] is told the bytes received so far and the total the server declared (-1 when it did not),
 * at most about every 250 ms and once at the end, on the downloading thread.
 */
fun downloadFile(url: String, to: File, maxBytes: Long = Long.MAX_VALUE, onProgress: ((received: Long, total: Long) -> Unit)? = null) {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 30000
        readTimeout = 60000
    }
    try {
        if (connection.responseCode != 200) throw IOException("Download failed: ${connection.responseCode}")
        if (connection.contentLengthLong > maxBytes) throw IOException("Download exceeds $maxBytes bytes")
        connection.inputStream.use { input ->
            FileOutputStream(to, false).use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                var reported = 0L
                val declared = connection.contentLengthLong
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (onProgress != null) {
                        val now = System.nanoTime()
                        if (now - reported >= 250_000_000L) {
                            reported = now
                            onProgress(total, declared)
                        }
                    }
                    if (total > maxBytes) {
                        output.close()
                        to.delete()
                        throw IOException("Download exceeds $maxBytes bytes")
                    }
                    output.write(buffer, 0, read)
                }
                onProgress?.invoke(total, declared)
            }
        }
    } finally {
        connection.disconnect()
    }
}
