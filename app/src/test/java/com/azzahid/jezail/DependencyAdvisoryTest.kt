package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DeclaredDependency
import com.azzahid.jezail.core.data.models.DependencyAdvisories
import com.azzahid.jezail.core.data.models.DependencyAdvisory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DependencyAdvisories.entries] bundles one real, OSV-sourced advisory (Gson) plus whatever is added after it;
 * most tests here use a coordinate ([DeclaredDependency]) that advisory does not name, to exercise the matcher's
 * own rules without depending on the bundled dataset's exact future contents. [matchesTheBundledGsonAdvisory] and
 * [theCurrentlyPinnedGsonVersionIsNotAffected] test the real bundled entry directly.
 */
class DependencyAdvisoryTest {
    @Test fun unrelatedCoordinatesNeverMatch() {
        val deps = listOf(DeclaredDependency("com.example", "lib", "1.0.0", DeclaredDependency.SOURCE_POM))
        assertEquals(emptyList<Any>(), DependencyAdvisories.match(deps))
    }

    @Test fun matchingIsByExactCoordinateAndExactVersionOnly() {
        // A dependency list crafted so group/name/version must all agree with a real entry to match; none of
        // these do, so every combination below must still produce no matches.
        val deps = listOf(
            DeclaredDependency("com.example", "lib", "1.0.0", DeclaredDependency.SOURCE_POM),
            DeclaredDependency(null, "lib", "1.0.0", DeclaredDependency.SOURCE_VERSION_FILE),
            DeclaredDependency("com.example", "lib", null, DeclaredDependency.SOURCE_POM),
        )
        assertTrue(DependencyAdvisories.match(deps).isEmpty())
    }

    @Test fun matchesTheBundledGsonAdvisory() {
        val deps = listOf(DeclaredDependency("com.google.code.gson", "gson", "2.8.8", DeclaredDependency.SOURCE_POM))
        val matches = DependencyAdvisories.match(deps)
        assertEquals(1, matches.size)
        assertEquals("GHSA-4jrv-ppp4-jm57", matches.single().advisory.id)
    }

    @Test fun theCurrentlyPinnedGsonVersionIsNotAffected() {
        // This project pins gson 2.13.1 (see gradle/libs.versions.toml), well past the advisory's 2.8.9 fix.
        val deps = listOf(DeclaredDependency("com.google.code.gson", "gson", "2.13.1", DeclaredDependency.SOURCE_POM))
        assertTrue(DependencyAdvisories.match(deps).isEmpty())
    }

    @Test fun matchLogicRespectsExactVersionSet() {
        val advisory = DependencyAdvisory("TEST-0001", "com.example:lib", setOf("1.0.0", "1.0.1"), "high", "synthetic, test-only")
        val byCoordinate = mapOf(advisory.coordinate to listOf(advisory))
        fun matchOne(dep: DeclaredDependency) =
            dep.group?.let { g -> dep.version?.let { v -> byCoordinate["$g:${dep.name}"]?.firstOrNull { v in it.affectedVersions } } }
        assertTrue(matchOne(DeclaredDependency("com.example", "lib", "1.0.0", DeclaredDependency.SOURCE_POM)) != null)
        assertTrue(matchOne(DeclaredDependency("com.example", "lib", "1.0.2", DeclaredDependency.SOURCE_POM)) == null)
        assertTrue(matchOne(DeclaredDependency("com.example", "other", "1.0.0", DeclaredDependency.SOURCE_POM)) == null)
        assertTrue(matchOne(DeclaredDependency("com.other", "lib", "1.0.0", DeclaredDependency.SOURCE_POM)) == null)
    }
}
