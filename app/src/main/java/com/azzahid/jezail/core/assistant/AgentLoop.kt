package com.azzahid.jezail.core.assistant

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout

internal data class AgentMessage(val role: String, val content: String)

internal fun interface AgentModel {
    suspend fun complete(messages: List<AgentMessage>): String
}

internal fun interface AgentToolExecutor {
    suspend fun execute(call: AgentToolCall): String
}

internal sealed interface AgentProgress {
    data class ModelTurn(val number: Int) : AgentProgress
    data class ToolStarted(val number: Int, val call: AgentToolCall) : AgentProgress
    data class ToolFinished(val number: Int, val call: AgentToolCall, val resultSummary: String) : AgentProgress
}

/**
 * Bounded LFM3 tool loop. The model can request typed tools, but only the injected Kotlin executor
 * can produce results. Unknown/malformed calls stop the run; tool failures become bounded tool data.
 */
internal object AgentLoop {
    const val MAX_MODEL_TURNS = 5
    const val MAX_TOOL_CALLS = 6
    const val MAX_MODEL_OUTPUT_CHARS = 8192
    const val MAX_TOOL_RESULT_CHARS = 4096
    const val MAX_TRANSCRIPT_CHARS = 32768
    const val TIMEOUT_MILLIS = 180_000L

    suspend fun run(
        systemPrompt: String,
        request: String,
        model: AgentModel,
        executor: AgentToolExecutor,
        onProgress: (AgentProgress) -> Unit = {},
    ): String = withTimeout(TIMEOUT_MILLIS) {
        require(systemPrompt.isNotBlank() && systemPrompt.length <= 8192)
        require(request.isNotBlank() && request.length <= 8192)
        val messages = mutableListOf(
            AgentMessage("system", systemPrompt),
            AgentMessage("user", request),
        )
        var toolCount = 0
        repeat(MAX_MODEL_TURNS) { turnIndex ->
            onProgress(AgentProgress.ModelTurn(turnIndex + 1))
            val output = model.complete(messages)
            require(output.length <= MAX_MODEL_OUTPUT_CHARS) { "Agent model output exceeds limit" }
            when (val turn = AgentToolRegistry.parseTurn(output)) {
                is AgentTurn.Final -> {
                    require(turn.text.isNotBlank()) { "Agent returned an empty answer" }
                    return@withTimeout turn.text
                }
                is AgentTurn.Tools -> {
                    messages += AgentMessage("assistant", output)
                    for (call in turn.calls) {
                        toolCount++
                        require(toolCount <= MAX_TOOL_CALLS) { "Agent tool-call budget exceeded" }
                        onProgress(AgentProgress.ToolStarted(toolCount, call))
                        val result = try {
                            executor.execute(call)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            """{"ok":false,"error":"Tool execution failed."}"""
                        }
                        val bounded = if (result.length <= MAX_TOOL_RESULT_CHARS) result
                            else """{"ok":false,"error":"Tool result exceeded limit."}"""
                        messages += AgentMessage("tool", bounded)
                        require(messages.sumOf { it.role.length + it.content.length } <= MAX_TRANSCRIPT_CHARS) {
                            "Agent transcript exceeds limit"
                        }
                        onProgress(AgentProgress.ToolFinished(toolCount, call, AgentToolRegistry.progressSummary(call, bounded)))
                    }
                }
            }
        }
        error("Agent model-turn budget exceeded without a final answer")
    }
}
