package com.azzahid.jezail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * P0.7 b / D2: authentication is mandatory and nothing may read a stored `auth_enabled` preference, so a legacy
 * `auth_enabled=false` cannot disable it. A source guard rather than a preferences fixture, because the key is not
 * read anywhere: the migration is "ignore it". Reintroducing an off switch (by that key or a literal flag) fails here.
 */
class NoAuthOffSwitchTest {
    private val sources: List<File> = run {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    @Test fun sourcesAreFound() {
        assertTrue("found ${sources.size} sources", sources.size > 50)
    }

    @Test fun noCodeReadsTheLegacyAuthEnabledKey() {
        val readers = sources.filter { file ->
            file.readLines().any { line ->
                val code = line.substringBefore("//").trim()
                !code.startsWith("*") && !code.startsWith("/*") && Regex("\"auth_enabled\"|KEY_AUTH_ENABLED|authEnabled").containsMatchIn(code)
            }
        }
        assertEquals("these files reference the removed auth switch: $readers", emptyList<File>(), readers)
    }

    @Test fun theAuthPluginHasNoConditionalAroundTokenChecks() {
        val server = sources.single { it.name == "HttpServer.kt" }.readText()
        assertTrue(server.contains("AuthManager.validateToken"))
        assertTrue("an env or preference flag must not gate AuthPlugin", !Regex("if\\s*\\(\\s*(Preferences|AuthManager)\\.[A-Za-z]*[Ee]nabled").containsMatchIn(server))
    }
}
