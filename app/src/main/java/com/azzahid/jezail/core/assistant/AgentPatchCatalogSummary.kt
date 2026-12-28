package com.azzahid.jezail.core.assistant

import com.azzahid.jezail.core.data.models.PatchCatalog
import kotlinx.serialization.json.*

/** A bounded, explicit projection of patch capability metadata for the local agent. */
internal object AgentPatchCatalogSummary {
    const val MAX_RESULTS = 8

    fun nativeEditor(capabilityId: String) = PatchCatalog.capabilities.singleOrNull { capability ->
        capability.id == capabilityId && capability.engineSupported &&
            capability.availability == com.azzahid.jezail.core.data.models.PatchAvailability.NATIVE_EDITOR
    }

    fun search(query: String): JsonObject {
        require(query.length <= 120 && query.none(Char::isISOControl))
        val matches = PatchCatalog.search(query)
        val shown = matches.take(MAX_RESULTS)
        return buildJsonObject {
            put("ok", true)
            put("capabilities", JsonArray(shown.map { capability ->
                buildJsonObject {
                    put("id", capability.id)
                    put("title", capability.title)
                    put("category", capability.category.label)
                    put("summary", capability.summary.take(240))
                    put("availability", capability.availability.name.lowercase())
                    put("engine_supported", capability.engineSupported)
                }
            }))
            put("truncated", matches.size > shown.size)
            put("total_matches", matches.size)
        }
    }
}
