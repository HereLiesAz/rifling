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

    private val CONTROL_MARKERS = listOf("<|", "<think>", "</think>", "<tool_call>", "</tool_call>")

    /**
     * Neutralise chat-template and tool markers in material the model is shown, by replacing the marker's first
     * character with the fullwidth U+FF1C. The native `safe_content` in `local_inference.cpp` does the same and remains
     * the authority at the template boundary; this copy runs first so the behaviour is testable on the JVM and the
     * native side only ever sees already-escaped text. Keep both marker lists identical.
     */
    internal fun escapeControlMarkers(text: String): String =
        CONTROL_MARKERS.fold(text) { acc, marker -> acc.replace(marker, "\uFF1C" + marker.substring(1)) }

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
        completeMessages(context, model, AssistantChatClient.localMessages(model, prompt, preview).toList())

    /** Run one local model turn over a role-aware conversation, including prior assistant tool calls and tool results. */
    suspend fun completeMessages(context: Context, model: AzphaltModel, messages: List<AgentMessage>): String =
        completeEncoded(context, model, messages.map { it.role + "\u0000" + it.content })

    private suspend fun completeEncoded(context: Context, model: AzphaltModel, encodedMessages: List<String>): String =
        try {
            withTimeout(TIMEOUT_MILLIS) { generate(context, model, encodedMessages) }
        } catch (e: TimeoutCancellationException) {
            throw IllegalStateException("Local inference timed out", e)
        }

    private suspend fun generate(context: Context, model: AzphaltModel, encodedMessages: List<String>): String =
        withContext(Dispatchers.IO) {
            check(loaded) { "Local inference is not available on this ABI" }
            require(encodedMessages.size in 2..12)
            require(encodedMessages.first().startsWith("system\\u0000"))
            require(encodedMessages.all { item ->
                val role = item.substringBefore('\\u0000')
                role in setOf("system", "user", "assistant", "tool") && item.length <= 32768
            })
            val local = requireNotNull(model.local)
            LocalModelStore.requireRam(context, local)
            InferenceGuard.refusal(context)?.let { error(it) }
            val file = LocalModelStore.verified(context, local) ?: error("Install verified weights first")
            val scope = currentCoroutineContext()
            val messages = encodedMessages.map { it.toByteArray(Charsets.UTF_8) }.toTypedArray()
            val bytes = generate(file.absolutePath, messages, CancellationProbe {
                runCatching { scope.ensureActive() }.isSuccess
            })
            scope.ensureActive()
            require(bytes != null && bytes.size <= MAX_REPLY_BYTES)
            decodeBounded(bytes).also { require(it.isNotBlank()) }
        }
}
