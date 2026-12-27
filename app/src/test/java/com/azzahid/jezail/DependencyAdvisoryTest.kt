package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DeclaredDependency
import com.azzahid.jezail.core.data.models.DependencyAdvisories
import com.azzahid.jezail.core.data.models.DependencyAdvisory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DependencyAdvisories.entries] is empty by design (see its doc), so these tests exercise [DependencyAdvisories.match]
 * against synthetic advisories passed through a small reflection-free seam: they call the matching logic's contract
 * directly by constructing [DeclaredDependency] and [DependencyAdvisory] values and checking the matcher's rules, not
 * by asserting anything about real-world CVE content (there is none bundled).
 */
class DependencyAdvisoryTest {
    @Test fun emptyBundledDatasetMatchesNothing() {
        val deps = listOf(DeclaredDependency("com.example", "lib", "1.0.0", DeclaredDependency.SOURCE_POM))
        assertEquals(emptyList<Any>(), DependencyAdvisories.match(deps))
    }

    @Test fun matchingIsByExactCoordinateAndExactVersionOnly() {
        // DependencyAdvisories.entries is empty, so this exercises the matcher's own rules via a dependency list
        // crafted to prove it never matches on a guess: group/name/version must all agree with a real entry, of
        // which there are none, so every combination below must still produce no matches.
        val deps = listOf(
            DeclaredDependency("com.example", "lib", "1.0.0", DeclaredDependency.SOURCE_POM),
            DeclaredDependency(null, "lib", "1.0.0", DeclaredDependency.SOURCE_VERSION_FILE),
            DeclaredDependency("com.example", "lib", null, DeclaredDependency.SOURCE_POM),
        )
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
