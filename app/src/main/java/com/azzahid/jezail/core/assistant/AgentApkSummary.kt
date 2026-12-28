package com.azzahid.jezail.core.assistant

import kotlinx.serialization.json.*

/** Projects PackageManager's serialized PackageInfo onto a small, stable, non-path-bearing APK summary. */
internal object AgentApkSummary {
    private const val FLAG_DEBUGGABLE = 0x2
    private const val MAX_PERMISSIONS = 12
    private const val MAX_COMPONENTS_PER_KIND = 2
    private const val MAX_NAME_CHARS = 96

    fun fromPackageInfo(packageName: String, raw: JsonElement): JsonObject {
        require(packageName.isNotBlank())
        val info = raw as? JsonObject ?: error("Package metadata is not an object")
        val app = info["applicationInfo"] as? JsonObject
        val flags = app?.get("flags")?.jsonPrimitive?.intOrNull ?: 0
        require(flags and FLAG_DEBUGGABLE != 0) { "Package is not currently marked debuggable" }
        fun primitive(source: JsonObject?, key: String): JsonElement {
            val value = source?.get(key)?.takeIf { it is JsonPrimitive && it !is JsonNull } ?: return JsonNull
            return if (value is JsonPrimitive && value.isString) JsonPrimitive(value.content.take(MAX_NAME_CHARS)) else value
        }
        fun names(key: String, limit: Int): JsonArray {
            val source = info[key] as? JsonArray ?: JsonArray(emptyList())
            return JsonArray(source.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
                .map { JsonPrimitive(it.take(MAX_NAME_CHARS)) }.take(limit))
        }
        fun components(key: String): JsonArray {
            val source = info[key] as? JsonArray ?: JsonArray(emptyList())
            return JsonArray(source.take(MAX_COMPONENTS_PER_KIND).mapNotNull { item ->
                val component = item as? JsonObject ?: return@mapNotNull null
                val name = (component["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: return@mapNotNull null
                buildJsonObject {
                    put("name", name.take(MAX_NAME_CHARS))
                    component["exported"]?.let { value ->
                        if (value is JsonPrimitive && value.booleanOrNull != null) put("exported", value)
                    }
                    component["enabled"]?.let { value ->
                        if (value is JsonPrimitive && value.booleanOrNull != null) put("enabled", value)
                    }
                    component["permission"]?.let { permission ->
                        if (permission is JsonPrimitive && permission.isString) put("permission", permission.content.take(MAX_NAME_CHARS))
                    }
                }
            })
        }
        return buildJsonObject {
            put("package_name", packageName)
            put("version_name", primitive(info, "versionName"))
            put("version_code", primitive(info, "versionCode"))
            put("target_sdk", primitive(app, "targetSdkVersion"))
            put("min_sdk", primitive(app, "minSdkVersion"))
            put("requested_permissions", names("requestedPermissions", MAX_PERMISSIONS))
            put("activities", components("activities"))
            put("services", components("services"))
            put("receivers", components("receivers"))
            put("providers", components("providers"))
            put("truncated", buildJsonObject {
                put("version_name", ((info["versionName"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.length ?: 0) > MAX_NAME_CHARS)
                put("permissions", ((info["requestedPermissions"] as? JsonArray)?.size ?: 0) > MAX_PERMISSIONS)
                for (key in listOf("activities", "services", "receivers", "providers")) {
                    put(key, ((info[key] as? JsonArray)?.size ?: 0) > MAX_COMPONENTS_PER_KIND)
                }
            })
        }
    }
}
