package com.azzahid.jezail.core.assistant

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AzphaltRepositoryTest {
    @Test
    fun parsesRepositoryJsonResponses() {
        val response = AzphaltRepository.Response(
            """{"packages":[{"id":"model"}],"pages":1}""".toByteArray(),
            "application/json; charset=utf-8",
        )
        val root = AzphaltRepository.parseJsonObject(response, "/packages")
        assertEquals("\"model\"", root["packages"]!!.jsonArray.single().jsonObject["id"].toString())
    }

    @Test
    fun rejectsStorefrontHtmlWithAnActionableError() {
        val response = AzphaltRepository.Response(
            "<!doctype html><html lang=\"en\"><head></head></html>".toByteArray(),
            "text/html; charset=utf-8",
        )
        val error = assertThrows(java.io.IOException::class.java) {
            AzphaltRepository.parseJsonObject(response, "/packages")
        }
        assertEquals(true, error.message!!.contains("returned text/html instead of JSON"))
        assertEquals(true, error.message!!.contains("<!doctype html>"))
    }
}
