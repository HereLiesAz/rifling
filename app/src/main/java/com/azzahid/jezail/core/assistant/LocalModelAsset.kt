package com.azzahid.jezail.core.assistant

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** Signed remote-asset descriptor. The actual file is verified before every inference. */
internal data class LocalModelAsset(
    val url: String, val checksum: String, val size: Long, val license: String, val minRamMB: Long?
) {
    companion object {
        const val MAX_BYTES = 4L * 1024 * 1024 * 1024
        /** Accept only HTTPS destinations without embedded credentials or fragments. */
        fun validateUrl(value: String): URI {
            val uri = URI(value)
            require(value.length <= 4096 && uri.scheme == "https" && !uri.host.isNullOrBlank() &&
                uri.userInfo == null && uri.rawFragment == null && (uri.port == -1 || uri.port == 443))
            return uri
        }
    }
}

/** One HTTP response from a [ModelDownloader]; closing it releases the connection. */
internal interface ModelResponse : Closeable {
    val status: Int
    val location: String?
    val body: InputStream
}

/** The network seam of [LocalModelStore.install]: one request, redirects never followed (the store validates each hop). */
internal fun interface ModelDownloader {
    fun open(uri: URI): ModelResponse
}

/** Production downloader: HTTPS with fixed timeouts, no redirect following and no content encoding. */
internal object HttpsModelDownloader : ModelDownloader {
    override fun open(uri: URI): ModelResponse {
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.setRequestProperty("Accept-Encoding", "identity")
            val code = connection.responseCode
            return object : ModelResponse {
                override val status = code
                override val location: String? get() = connection.getHeaderField("Location")
                override val body: InputStream get() = connection.inputStream
                override fun close() = connection.disconnect()
            }
        } catch (e: Throwable) {
            connection.disconnect()
            throw e
        }
    }
}

/** Private, checksum-addressed GGUF storage; no executable package payload is installed. */
internal object LocalModelStore {
    private data class VerifiedStamp(val path: String, val size: Long, val modified: Long)
    private val verifiedStamps = java.util.concurrent.ConcurrentHashMap<String, VerifiedStamp>()

    fun invalidate(checksum: String) { verifiedStamps.remove(checksum) }

    private fun target(context: Context, asset: LocalModelAsset): File =
        File(File(context.noBackupFilesDir, "assistant-models"), asset.checksum + ".gguf")

    /** Validate size, GGUF magic and SHA-256; cache success by private file path, size and mtime for this process. */
    suspend fun verified(context: Context, asset: LocalModelAsset): File? = withContext(Dispatchers.IO) {
        val file = target(context, asset)
        if (!file.isFile || file.length() != asset.size) {
            verifiedStamps.remove(asset.checksum)
            return@withContext null
        }
        val stamp = VerifiedStamp(file.absolutePath, file.length(), file.lastModified())
        if (verifiedStamps[asset.checksum] == stamp) return@withContext file
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val magic = ByteArray(4)
            if (input.read(magic) != 4 || !magic.contentEquals(byteArrayOf(71, 71, 85, 70))) return@withContext null
            digest.update(magic)
            val buffer = ByteArray(128 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val actual = "sha256-" + digest.digest().joinToString("") { "%02x".format(it) }
        val unchanged = file.isFile && file.length() == stamp.size &&
            file.lastModified() == stamp.modified && file.absolutePath == stamp.path
        if (actual == asset.checksum && unchanged) {
            verifiedStamps[asset.checksum] = stamp
            file
        } else {
            verifiedStamps.remove(asset.checksum)
            null
        }
    }

    /** A declared minimum must be sane and met by the device's total memory; no declaration means no requirement. */
    fun hasEnoughRam(totalMemBytes: Long, minRamMB: Long?): Boolean =
        minRamMB == null || minRamMB in 1..65536 && totalMemBytes / (1024 * 1024) >= minRamMB

    /** Enforced at install and again before every inference, since the asset descriptor outlives the install. */
    fun requireRam(context: Context, asset: LocalModelAsset) {
        if (asset.minRamMB == null) return
        val memory = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
        require(hasEnoughRam(memory.totalMem, asset.minRamMB)) { "Insufficient device RAM" }
    }

    /** Download only after user approval; never upload prompts or evidence. */
    suspend fun install(
        context: Context, asset: LocalModelAsset, downloader: ModelDownloader = HttpsModelDownloader,
        /** Bytes received so far and the asset's size, about every megabyte and at the end, so the screen can track the download. */
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        requireRam(context, asset)
        verified(context, asset)?.let { return@withContext it }
        val file = target(context, asset)
        check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
        require(file.parentFile!!.usableSpace >= asset.size) { "Insufficient storage" }
        val temp = File.createTempFile("download-", ".part", file.parentFile)
        try {
            var uri = LocalModelAsset.validateUrl(asset.url)
            var complete = false
            for (attempt in 0..5) {
                currentCoroutineContext().ensureActive()
                val response = downloader.open(uri)
                try {
                    val status = response.status
                    if (status in listOf(301, 302, 303, 307, 308)) {
                        uri = LocalModelAsset.validateUrl(uri.resolve(requireNotNull(response.location)).toString())
                        continue
                    }
                    require(status == 200)
                    val digest = MessageDigest.getInstance("SHA-256")
                    var count = 0L
                    var reported = 0L
                    response.body.use { input ->
                        temp.outputStream().buffered().use { output ->
                            val buffer = ByteArray(128 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buffer)
                                if (n < 0) break
                                require(n > 0 && n.toLong() <= asset.size - count)
                                output.write(buffer, 0, n)
                                digest.update(buffer, 0, n)
                                count += n
                                if (count - reported >= (1L shl 20)) {
                                    reported = count
                                    onProgress(count, asset.size)
                                }
                            }
                            onProgress(count, asset.size)
                        }
                    }
                    require(count == asset.size && "sha256-" + digest.digest().joinToString("") { "%02x".format(it) } == asset.checksum)
                    complete = true
                    break
                } finally { response.close() }
            }
            require(complete)
            currentCoroutineContext().ensureActive()
            check(temp.renameTo(file))
            verified(context, asset) ?: run { file.delete(); error("Invalid GGUF") }
        } finally { temp.delete() }
    }
}
