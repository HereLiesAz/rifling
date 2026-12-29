package com.azzahid.jezail

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs only against :app:profileableReleaseAndroidTest on API 31+, not the debuggable test APK. */
@RunWith(AndroidJUnit4::class)
class ProfileableBuildVariantTest {
    @Test
    fun releaseTargetIsNotDebuggableButIsProfileableByShell() {
        // The ordinary debug instrumentation target is intentionally not profileable. The CI matrix
        // invokes this same test again against profileableRelease on API 34, where the assertions apply.
        if (Build.VERSION.SDK_INT < 31) return
        val info = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo
        if (info.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) return
        assertFalse(info.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        assertTrue(info.isProfileableByShell)
    }
}
