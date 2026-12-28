package com.azzahid.jezail

import com.azzahid.jezail.core.assistant.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AgentLoopTest {
    @Test fun returnsFinalAnswerWithoutCallingTools() = runBlocking {
        var executed = false
        val answer = AgentLoop.run("system", "question", AgentModel { AgentTurnText.answer },
            AgentToolExecutor { executed = true; "unexpected" })
        assertEquals("The answer.", answer)
        assertFalse(executed)
    }

    @Test fun executesTypedToolAndReturnsItsRealResultToTheNextModelTurn() = runBlocking {
        val histories = mutableListOf<List<AgentMessage>>()
        val outputs = ArrayDeque(listOf(
            "<tool_call><function=list_debuggable_apps></function></tool_call>",
            "There is one debuggable app.",
        ))
        val model = AgentModel { messages -> histories += messages.toList(); outputs.removeFirst() }
        val answer = AgentLoop.run("system", "list apps", model, AgentToolExecutor {
            assertEquals(AgentToolCall.ListDebuggableApps, it)
            """{"ok":true,"apps":["com.example.app"]}"""
        })
        assertEquals("There is one debuggable app.", answer)
        assertEquals(listOf("system", "user", "assistant", "tool"), histories.last().map { it.role })
        assertTrue(histories.last().last().content.contains("com.example.app"))
    }

    @Test fun refusesUnknownToolBeforeExecutorCanRun() = runBlocking {
        var executed = false
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                AgentLoop.run("system", "request", AgentModel { "<tool_call><function=shell></function></tool_call>" },
                    AgentToolExecutor { executed = true; "bad" })
            }
        }
        assertFalse(executed)
    }

    @Test fun boundsTotalToolCallsAcrossTurns() = runBlocking {
        val response = "<tool_call><function=list_debuggable_apps></function></tool_call>" +
            "<tool_call><function=get_exported_report_summary></function></tool_call>"
        var calls = 0
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                AgentLoop.run("system", "request", AgentModel { response },
                    AgentToolExecutor { calls++; "ok" })
            }
        }
        assertEquals(6, calls)
    }

    @Test fun reportsBoundedToolResultSummariesToProgress() = runBlocking {
        val progress = mutableListOf<AgentProgress>()
        val outputs = ArrayDeque(listOf(
            "<tool_call><function=list_debuggable_apps></function></tool_call>",
            "Done.",
        ))
        AgentLoop.run("system", "request", AgentModel { outputs.removeFirst() },
            AgentToolExecutor { """{"ok":true,"packages":["com.example.one","com.example.two"]}""" },
            onProgress = progress::add)
        val finished = progress.filterIsInstance<AgentProgress.ToolFinished>().single()
        assertEquals("Returned 2 installed debuggable apps.", finished.resultSummary)
    }

    @Test fun reportsPatchCatalogSearchSummaryWithoutExposingRawPayload() = runBlocking {
        val progress = mutableListOf<AgentProgress>()
        val outputs = ArrayDeque(listOf(
            "<tool_call><function=search_patch_catalog><parameter=query>manifest</parameter></function></tool_call>",
            "Found the manifest editor.",
        ))
        AgentLoop.run("system", "find manifest editors", AgentModel { outputs.removeFirst() },
            AgentToolExecutor { """{"ok":true,"capabilities":[{"id":"manifest.flags"},{"id":"manifest.sdk"}],"total_matches":2}""" },
            onProgress = progress::add)
        val finished = progress.filterIsInstance<AgentProgress.ToolFinished>().single()
        assertEquals("Found 2 patch catalog capabilities.", finished.resultSummary)
    }

    @Test fun toolFailuresAreReturnedAsDataNotMistakenForSuccess() = runBlocking {
        val outputs = ArrayDeque(listOf(
            "<tool_call><function=list_debuggable_apps></function></tool_call>",
            "The tool failed.",
        ))
        val histories = mutableListOf<List<AgentMessage>>()
        val answer = AgentLoop.run("system", "request", AgentModel { messages ->
            histories += messages.toList()
            outputs.removeFirst()
        }, AgentToolExecutor { error("private exception details") })
        assertEquals("The tool failed.", answer)
        val toolResult = histories.last().last().content
        assertTrue(toolResult.contains("\"ok\":false"))
        assertFalse(toolResult.contains("private exception details"))
    }

    @Test fun failedToolProgressIsNotReportedAsSuccess() = runBlocking {
        val progress = mutableListOf<AgentProgress>()
        val outputs = ArrayDeque(listOf(
            "<tool_call><function=list_debuggable_apps></function></tool_call>",
            "The tool failed.",
        ))
        AgentLoop.run("system", "request", AgentModel { outputs.removeFirst() },
            AgentToolExecutor { error("private exception details") },
            onProgress = progress::add)
        val finished = progress.filterIsInstance<AgentProgress.ToolFinished>().single()
        assertEquals("Tool did not complete: Tool execution failed.", finished.resultSummary)
    }

    @Test fun cancellationPropagatesWithoutRetry() = runBlocking {
        var turns = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                AgentLoop.run("system", "request", AgentModel { turns++; throw CancellationException("cancel") },
                    AgentToolExecutor { "unused" })
            }
        }
        assertEquals(1, turns)
    }

    @Test fun rejectsOversizedModelOutput() = runBlocking {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                AgentLoop.run("system", "request", AgentModel { "x".repeat(AgentLoop.MAX_MODEL_OUTPUT_CHARS + 1) },
                    AgentToolExecutor { "unused" })
            }
        }
        Unit
    }

    private object AgentTurnText {
        const val answer = "The answer."
    }
}
