package com.azzahid.jezail

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.features.managers.ApkSignatureInspector
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verify the small signed instrumentation APK on the real Android crypto provider. */
@RunWith(AndroidJUnit4::class)
class ApkSignatureInspectorTest {
    @Test fun installedTestApkVerifiesWithoutBeingModified() {
        val context = InstrumentationRegistry.getInstrumentation().context
        val apk = File(context.applicationInfo.sourceDir)
        val length = apk.length()
        val result = ApkSignatureInspector.inspect(apk, Build.VERSION.SDK_INT)
        assertEquals(ApkSignatureStatus.VERIFIED, result.status)
        assertEquals(Build.VERSION.SDK_INT, result.checkedApi)
        assertTrue(result.verifiedSchemes.isNotEmpty())
        assertEquals(length, apk.length())
    }
}
