package com.azzahid.jezail.core.assistant

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.DiagnosticArchiveStore
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.ArchiveEntry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * In-process adapter from typed local-agent calls to the exact MCP diagnostic protocol.
 * It deliberately has no HTTP client, network access or privileged command surface.
 */
internal class AgentMcpToolAdapter(
    private val loadReport: suspend () -> DiagnosticSession?,
    private val loadArchived: suspend (String) -> DiagnosticSession?,
    private val listArchived: suspend () -> List<ArchiveEntry>,
) {
    suspend fun call(name: String, arguments: JsonObject): JsonObject? {
        val request = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "tools/call")
            put("params", buildJsonObject {
                put("name", name)
                put("arguments", arguments)
            })
        }
        val response = McpDiagnosticProtocol.handle(
            request.toString(),
            loadArchived = loadArchived,
            listArchived = listArchived,
            loadReport = loadReport,
        )
        return response?.get("result")?.jsonObject?.get("structuredContent")?.jsonObject
    }
}
