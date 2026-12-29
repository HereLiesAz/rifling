package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.MappingRetracer
import com.azzahid.jezail.core.data.models.StaticNameMappingReader
import com.google.gson.JsonParser
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** Pins the shipped retracer to independently captured R8 output, not a hand-authored mapping fixture. */
class MappingRetracerGroundTruthTest {
    @Test
    fun realObfuscatedReleaseMappingMatchesIndependentContractAndRetraces() {
        val expectedBytes = requireNotNull(javaClass.classLoader?.getResourceAsStream("expected.json")).use { it.readBytes() }
        val mappingBytes = requireNotNull(javaClass.classLoader?.getResourceAsStream("expected-mapping.txt")).use { it.readBytes() }
        val expected = JsonParser.parseString(String(expectedBytes, Charsets.UTF_8)).asJsonObject
        val digest = MessageDigest.getInstance("SHA-256").digest(mappingBytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected.get("mappingFileSha256").asString, digest)

        val classes = expected.getAsJsonArray("classes")
        val target = classes.map { it.asJsonObject }.single {
            it.get("originalName").asString == "com.hereliesaz.rifling.fixtureapp.ObfuscationTarget"
        }
        val originalClass = target.get("originalName").asString
        val obfuscatedClass = target.get("obfuscatedName").asString
        assertEquals("a", obfuscatedClass)
        val activity = classes.map { it.asJsonObject }.single {
            it.get("originalName").asString == "com.hereliesaz.rifling.fixtureapp.FixtureActivity"
        }
        assertEquals("com.hereliesaz.rifling.fixtureapp.FixtureActivity", activity.get("obfuscatedName").asString)

        val method = target.getAsJsonArray("methods").single().asJsonObject
        val originalMethod = method.get("originalName").asString
        val obfuscatedMethod = method.get("obfuscatedName").asString
        assertEquals("a", obfuscatedMethod)

        val mapping = StaticNameMappingReader.read(mappingBytes.inputStream())
        val retraced = MappingRetracer.retrace(mapping, obfuscatedClass, obfuscatedMethod, 2)
        assertEquals(1, retraced.size)
        assertEquals(originalClass, retraced.single().className)
        assertEquals(originalMethod, retraced.single().methodName)
        assertEquals(10, retraced.single().line)
    }
}
