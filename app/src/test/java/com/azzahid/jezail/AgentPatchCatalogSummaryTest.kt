package com.azzahid.jezail

import com.azzahid.jezail.core.assistant.AgentPatchCatalogSummary
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AgentPatchCatalogSummaryTest {
    @Test fun returnsNativeEditorAvailabilityAndEngineSupport() {
        val result = AgentPatchCatalogSummary.search("manifest")
        assertTrue(result["ok"]!!.jsonPrimitive.boolean)
        val capabilities = result["capabilities"]!!.jsonArray
        assertTrue(capabilities.isNotEmpty())
        assertTrue(capabilities.any {
            it.jsonObject["availability"]!!.jsonPrimitive.content == "native_editor" &&
                it.jsonObject["engine_supported"]!!.jsonPrimitive.boolean
        })
    }

    @Test fun distinguishesRestrictedCapabilitiesFromAvailableEditors() {
        val result = AgentPatchCatalogSummary.search("restricted")
        val capability = result["capabilities"]!!.jsonArray.single().jsonObject
        assertEquals("restricted", capability["availability"]!!.jsonPrimitive.content)
        assertFalse(capability["engine_supported"]!!.jsonPrimitive.boolean)
    }

    @Test fun capsResultsAndReportsTruncation() {
        val result = AgentPatchCatalogSummary.search("")
        assertEquals(AgentPatchCatalogSummary.MAX_RESULTS, result["capabilities"]!!.jsonArray.size)
        assertTrue(result.toString().length <= 4096)
        assertTrue(result["truncated"]!!.jsonPrimitive.boolean)
        assertTrue(result["total_matches"]!!.jsonPrimitive.int > AgentPatchCatalogSummary.MAX_RESULTS)
    }

    @Test fun onlyImplementedNativeEditorsCanBeOpenedByAgentApproval() {
        assertEquals("manifest.identity", AgentPatchCatalogSummary.nativeEditor("manifest.identity")?.id)
        assertNull(AgentPatchCatalogSummary.nativeEditor("dex.smali"))
        assertNull(AgentPatchCatalogSummary.nativeEditor("native.library"))
        assertNull(AgentPatchCatalogSummary.nativeEditor("restricted.evasion"))
        assertNull(AgentPatchCatalogSummary.nativeEditor("made.up.capability"))
    }

    @Test fun rejectsOversizedOrControlCharacterQueries() {
        assertThrows(IllegalArgumentException::class.java) { AgentPatchCatalogSummary.search("x".repeat(121)) }
        assertThrows(IllegalArgumentException::class.java) { AgentPatchCatalogSummary.search("manifest\n") }
    }
}
