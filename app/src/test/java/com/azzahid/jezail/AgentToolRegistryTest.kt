package com.azzahid.jezail

import com.azzahid.jezail.core.assistant.AgentToolCall
import com.azzahid.jezail.core.assistant.AgentToolRegistry
import com.azzahid.jezail.core.assistant.AgentTurn
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AgentToolRegistryTest {
    @Test fun exposesOnlyTheBoundedCatalog() {
        val names = AgentToolRegistry.promptDefinitions().map {
            it.jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content
        }
        assertEquals(listOf("list_debuggable_apps", "get_exported_report_summary", "search_patch_catalog", "get_recording_status", "inspect_debuggable_apk",
            "propose_start_recording", "propose_patch_workspace", "propose_analyze_installed_apks"), names)
        assertFalse(AgentToolRegistry.promptBlock().contains("shell"))
        assertFalse(AgentToolRegistry.promptBlock().contains("root"))
        assertTrue(AgentToolRegistry.promptBlock().startsWith("<tools>\n"))
        assertTrue(AgentToolRegistry.promptBlock().endsWith("\n</tools>"))
        val schemaLines = AgentToolRegistry.promptBlock().removePrefix("<tools>\n")
            .removeSuffix("\n</tools>").lines()
        val firstSchema = Json.parseToJsonElement(schemaLines.first()).jsonObject
        assertEquals(setOf("name", "description", "parameters"), firstSchema.keys)
    }

    @Test fun stripsPrivateThinkingFromFinalAnswersAndToolCommentary() {
        assertEquals(AgentTurn.Final("Answer"),
            AgentToolRegistry.parseTurn("<think>private reasoning</think>Answer"))
        val turn = AgentToolRegistry.parseTurn(
            "<think>private tool reasoning</think>Checking.\n<tool_call><function=list_debuggable_apps></function></tool_call>"
        ) as AgentTurn.Tools
        assertEquals("Checking.", turn.commentary)
    }

    @Test fun parsesReadOnlyCallsAndFinalText() {
        assertEquals(AgentTurn.Tools(listOf(AgentToolCall.ListDebuggableApps), ""),
            AgentToolRegistry.parseTurn("<tool_call><function=list_debuggable_apps></function></tool_call>"))
        assertEquals(AgentTurn.Final("Answer"), AgentToolRegistry.parseTurn("<think>reasoning</think>Answer"))
    }

    @Test fun parsesPatchWorkspaceOnlyAsAnApprovalProposal() {
        val text = "<tool_call><function=propose_patch_workspace>" +
            "<parameter=package_name>com.example.app</parameter>" +
            "<parameter=capability_id>manifest.identity</parameter></function></tool_call>"
        assertEquals(AgentTurn.Tools(listOf(AgentToolCall.ProposeOpenPatchWorkspace("com.example.app", "manifest.identity")), ""),
            AgentToolRegistry.parseTurn(text))
    }

    @Test fun parsesOnlyApprovalGatedMutationProposals() {
        val recording = "<tool_call><function=propose_start_recording>" +
            "<parameter=package_name>com.example.app</parameter>" +
            "<parameter=capture_ui>true</parameter><parameter=capture_logcat>false</parameter>" +
            "</function></tool_call>"
        assertEquals(AgentTurn.Tools(listOf(AgentToolCall.ProposeStartRecording("com.example.app", true, false)), ""),
            AgentToolRegistry.parseTurn(recording))
        val analysis = "<tool_call><function=propose_analyze_installed_apks>" +
            "<parameter=package_name>com.example.app</parameter></function></tool_call>"
        assertEquals(AgentTurn.Tools(listOf(AgentToolCall.ProposeAnalyzeInstalledApks("com.example.app")), ""),
            AgentToolRegistry.parseTurn(analysis))
    }

    @Test fun parsesReadOnlyPatchCatalogSearch() {
        assertEquals(AgentTurn.Tools(listOf(AgentToolCall.SearchPatchCatalog("manifest")), ""),
            AgentToolRegistry.parseTurn("<tool_call><function=search_patch_catalog><parameter=query>manifest</parameter></function></tool_call>"))
        val oversized = "<tool_call><function=search_patch_catalog><parameter=query>" +
            "x".repeat(121) + "</parameter></function></tool_call>"
        assertThrows(IllegalArgumentException::class.java) { AgentToolRegistry.parseTurn(oversized) }
    }

    @Test fun parsesReadOnlyRecordingAndApkInspectionCalls() {
        assertEquals(AgentTurn.Tools(listOf(AgentToolCall.GetRecordingStatus), ""),
            AgentToolRegistry.parseTurn("<tool_call><function=get_recording_status></function></tool_call>"))
        assertEquals(AgentTurn.Tools(listOf(AgentToolCall.InspectDebuggableApk("com.example.app")), ""),
            AgentToolRegistry.parseTurn("<tool_call><function=inspect_debuggable_apk><parameter=package_name>com.example.app</parameter></function></tool_call>"))
    }

    @Test fun rejectsUnknownToolsExtraArgumentsAndMalformedEnvelopes() {
        val values = listOf(
            "<tool_call><function=run_shell></function></tool_call>",
            "<tool_call><function=list_debuggable_apps><parameter=cmd>id</parameter></function></tool_call>",
            "<tool_call><function=list_debuggable_apps></tool_call>",
            "<tool_call><function=list_debuggable_apps></function>",
            "<tool_call><function=list_debuggable_apps></function><parameter=x>y</parameter></tool_call>",
        )
        values.forEach { assertThrows(IllegalArgumentException::class.java) { AgentToolRegistry.parseTurn(it) } }
    }

    @Test fun rejectsInvalidPackagesFlagsDuplicateParametersAndCalls() {
        val values = listOf(
            "<tool_call><function=propose_analyze_installed_apks><parameter=package_name>../../data</parameter></function></tool_call>",
            "<tool_call><function=propose_start_recording><parameter=package_name>com.example.app</parameter><parameter=capture_ui>yes</parameter><parameter=capture_logcat>false</parameter></function></tool_call>",
            "<tool_call><function=propose_analyze_installed_apks><parameter=package_name>com.example.app</parameter><parameter=package_name>com.example.app</parameter></function></tool_call>",
            "<tool_call><function=list_debuggable_apps></function></tool_call><tool_call><function=list_debuggable_apps></function></tool_call>",
        )
        values.forEach { assertThrows(IllegalArgumentException::class.java) { AgentToolRegistry.parseTurn(it) } }
        val tooMany = "<tool_call><function=list_debuggable_apps></function></tool_call>".repeat(3)
        assertThrows(IllegalArgumentException::class.java) { AgentToolRegistry.parseTurn(tooMany) }
    }

    @Test fun enforcesOutputAndParameterBounds() {
        assertThrows(IllegalArgumentException::class.java) { AgentToolRegistry.parseTurn("x".repeat(32769)) }
        val oversized = "<tool_call><function=propose_analyze_installed_apks><parameter=package_name>" +
            "a".repeat(513) + "</parameter></function></tool_call>"
        assertThrows(IllegalArgumentException::class.java) { AgentToolRegistry.parseTurn(oversized) }
    }
}
