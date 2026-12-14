package com.azzahid.jezail.core.assistant

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** JNI text generation only; no external endpoint, command or MCP dispatch. */
internal object LocalInference {
    private val loaded by lazy { runCatching { System.loadLibrary("rifling_llama") }.isSuccess }
    private external fun generate(path: String, messages: Array<ByteArray>, cancelled: CancellationProbe): ByteArray?
    /** Invoked by native code on the calling thread between decode batches. */
    internal class CancellationProbe(private val active: () -> Boolean) {
        fun cancelled(): Boolean = !active()
    }
    suspend fun complete(context: Context, model: AzphaltModel, prompt: String, preview: String?): String =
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
            require(bytes != null && bytes.size <= 131072)
            bytes.toString(Charsets.UTF_8).take(32768).also { require(it.isNotBlank()) }
        }
}
