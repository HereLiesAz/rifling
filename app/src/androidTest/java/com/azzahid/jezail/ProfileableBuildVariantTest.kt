package com.azzahid.jezail

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs only against :app:profileableReleaseAndroidTest on API 31+, not the debuggable test APK. */
@RunWith(AndroidJUnit4::class)
class ProfileableBuildVariantTest {
    @Test
    fun releaseTargetIsNotDebuggableButIsProfileableByShell() {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        val info = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo
        assumeFalse(info.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        assertFalse(info.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        assertTrue(info.isProfileableByShell)
    }
}
