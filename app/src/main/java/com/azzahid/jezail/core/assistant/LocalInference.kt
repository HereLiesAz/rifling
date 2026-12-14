package com.azzahid.jezail.core.assistant

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** JNI text generation only; no external endpoint, command or MCP dispatch. */
internal object LocalInference {
    private val loaded by lazy { runCatching { System.loadLibrary("rifling_llama") }.isSuccess }
    private external fun generate(path: String, messages: Array<ByteArray>, cancelled: CancellationProbe): ByteArray?
    /** Invoked by native code on the calling thread between decode batches. */
    internal class CancellationProbe(private val active: () -> Boolean) {
        fun cancelled(): Boolean = !active()
    }
    /** A generation that has not finished in this long is cancelled; the native loop polls for cancellation. */
    const val TIMEOUT_MILLIS = 5 * 60 * 1000L
    private const val MAX_REPLY_BYTES = 131072
    private const val MAX_REPLY_CHARS = 32768

    /**
     * Decode native output that may end in the middle of a multi-byte character (the native side cuts at a byte limit).
     * An incomplete trailing sequence is dropped rather than shown as a replacement character.
     */
    internal fun decodeBounded(bytes: ByteArray): String {
        var end = bytes.size
        var back = 0
        while (end - 1 - back >= 0 && back < 4 && (bytes[end - 1 - back].toInt() and 0xC0) == 0x80) back++
        if (end - 1 - back >= 0) {
            val lead = bytes[end - 1 - back].toInt() and 0xFF
            val need = when {
                lead >= 0xF0 -> 4
                lead >= 0xE0 -> 3
                lead >= 0xC0 -> 2
                else -> 1
            }
            if (need > 1 && back + 1 < need) end = end - 1 - back
        }
        return String(bytes, 0, end, Charsets.UTF_8).take(MAX_REPLY_CHARS)
    }

    suspend fun complete(context: Context, model: AzphaltModel, prompt: String, preview: String?): String =
        try {
            withTimeout(TIMEOUT_MILLIS) { generate(context, model, prompt, preview) }
        } catch (e: TimeoutCancellationException) {
            // A timeout is a failure the operator should see, not a silent cancellation.
            throw IllegalStateException("Local inference timed out", e)
        }

    private suspend fun generate(context: Context, model: AzphaltModel, prompt: String, preview: String?): String =
        withContext(Dispatchers.IO) {
            check(loaded) { "Local inference is not available on this ABI" }
            val local = requireNotNull(model.local)
            LocalModelStore.requireRam(context, local)
            val file = LocalModelStore.verified(context, local) ?: error("Install verified weights first")
            val scope = currentCoroutineContext()
            val messages = AssistantChatClient.localMessages(model, prompt, preview)
                .map { it.toByteArray(Charsets.UTF_8) }.toTypedArray()
            val bytes = generate(file.absolutePath, messages, CancellationProbe {
                runCatching { scope.ensureActive() }.isSuccess
            })
            scope.ensureActive()
            require(bytes != null && bytes.size <= MAX_REPLY_BYTES)
            decodeBounded(bytes).also { require(it.isNotBlank()) }
        }
}
