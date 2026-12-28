package com.azzahid.jezail

import com.azzahid.jezail.core.assistant.AgentApkSummary
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AgentApkSummaryTest {
    @Test fun projectsOnlyAllowlistedPackageMetadata() {
        val raw = Json.parseToJsonElement("""
            {
              "packageName":"com.example.app","versionName":"1.2","versionCode":42,
              "sourceDir":"/data/app/private/base.apk",
              "applicationInfo":{"flags":2,"targetSdkVersion":35,"minSdkVersion":24,"sourceDir":"/data/app/private/base.apk","metaData":{"secret":"hidden"}},
              "requestedPermissions":["android.permission.INTERNET","android.permission.CAMERA"],
              "activities":[{"name":"com.example.Main","exported":true,"enabled":true,"permission":"com.example.ACCESS","metaData":{"secret":"hidden"}}],
              "services":[{"name":"com.example.Sync","exported":false,"enabled":true}],
              "receivers":[],"providers":[{"name":"com.example.Provider","exported":false,"enabled":true}]
            }
        """.trimIndent())
        val summary = AgentApkSummary.fromPackageInfo("com.example.app", raw)
        assertEquals("com.example.app", summary["package_name"]!!.jsonPrimitive.content)
        assertEquals(35, summary["target_sdk"]!!.jsonPrimitive.int)
        assertEquals(24, summary["min_sdk"]!!.jsonPrimitive.int)
        assertEquals(2, summary["requested_permissions"]!!.jsonArray.size)
        assertEquals("com.example.Main", summary["activities"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content)
        assertFalse(summary.toString().contains("/data/app/private"))
        assertFalse(summary.toString().contains("hidden"))
        assertFalse(summary.toString().contains("sourceDir"))
    }

    @Test fun boundsUntrustedVersionName() {
        val raw = buildJsonObject {
            put("applicationInfo", buildJsonObject { put("flags", 2) })
            put("versionName", "v".repeat(5000))
        }
        val summary = AgentApkSummary.fromPackageInfo("com.example.app", raw)
        assertEquals(96, summary["version_name"]!!.jsonPrimitive.content.length)
        assertTrue(summary["truncated"]!!.jsonObject["version_name"]!!.jsonPrimitive.boolean)
        assertTrue(summary.toString().length <= 4096)
    }

    @Test fun boundsPermissionsAndComponentCollections() {
        val permissions = JsonArray((0 until 40).map { JsonPrimitive("permission.$it") })
        val components = JsonArray((0 until 20).map { index ->
            buildJsonObject { put("name", "com.example.Component$index"); put("exported", index % 2 == 0) }
        })
        val raw = buildJsonObject {
            put("applicationInfo", buildJsonObject { put("flags", 2) })
            put("requestedPermissions", permissions)
            put("activities", components)
        }
        val summary = AgentApkSummary.fromPackageInfo("com.example.app", raw)
        assertEquals(12, summary["requested_permissions"]!!.jsonArray.size)
        assertEquals(2, summary["activities"]!!.jsonArray.size)
        assertTrue(summary["truncated"]!!.jsonObject["permissions"]!!.jsonPrimitive.boolean)
        assertTrue(summary["truncated"]!!.jsonObject["activities"]!!.jsonPrimitive.boolean)
        assertTrue(summary.toString().length <= 4096)
    }

    @Test fun rejectsPackagesThatAreNoLongerDebuggable() {
        val raw = buildJsonObject {
            put("applicationInfo", buildJsonObject { put("flags", 0) })
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentApkSummary.fromPackageInfo("com.example.app", raw)
        }
    }

    @Test fun rejectsNonObjectPackageMetadata() {
        assertThrows(IllegalStateException::class.java) {
            AgentApkSummary.fromPackageInfo("com.example.app", JsonPrimitive("invalid"))
        }
    }
}
