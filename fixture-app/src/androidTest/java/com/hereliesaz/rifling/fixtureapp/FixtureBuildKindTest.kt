package com.hereliesaz.rifling.fixtureapp

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Confirms the installed fixture's real package flags match its selected Gradle build type. */
@RunWith(AndroidJUnit4::class)
class FixtureBuildKindTest {
    @Test
    fun installedVariantHasItsExpectedDebugAndProfileableFlags() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val info = context.applicationInfo
        val expectedDebuggable = BuildConfig.BUILD_TYPE == "debug"
        assertEquals(
            "debuggable flag for ${BuildConfig.BUILD_TYPE}",
            expectedDebuggable,
            info.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        )

        // The platform exposes profileable-by-shell starting at API 29. API 24 instrumentation still
        // verifies the debug/release distinction; API 29+ verifies profileableRelease independently.
        assumeTrue("profileable-by-shell is unavailable before API 29", Build.VERSION.SDK_INT >= 29)
        val expectedProfileable = BuildConfig.BUILD_TYPE == "profileableRelease"
        assertEquals(
            "profileable-by-shell flag for ${BuildConfig.BUILD_TYPE}",
            expectedProfileable,
            info.isProfileableByShell
        )
        if (BuildConfig.BUILD_TYPE == "obfuscatedRelease") {
            assertTrue("obfuscated fixture must be a release build", !expectedDebuggable && !expectedProfileable)
        }
    }
}
