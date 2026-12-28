package com.hereliesaz.rifling.fixtureapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hereliesaz.rifling.trace.PassiveTrace
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** Exercises the real trace producer from an installed, debuggable fixture application. */
@RunWith(AndroidJUnit4::class)
class PassiveTraceFixtureTest {

    @Test
    fun debugFixtureEmitsAnImportableTraceWithoutRawValues() {
        assumeTrue("PassiveTrace execution is exercised only in the debuggable fixture", BuildConfig.BUILD_TYPE == "debug")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recorder = PassiveTrace.start(context)
        val result = recorder.observe(
            PassiveTrace.Site(PassiveTrace.Category.JAVA_KOTLIN, 7, "fixture.Operation.run"),
            1
        ) { "fixture-result" }

        assertEquals("fixture-result", result)
        recorder.stop()
        assertTrue(recorder.isReady())

        val output = ByteArrayOutputStream()
        recorder.writeReport(output)
        val report = JSONObject(output.toString(Charsets.UTF_8.name()))
        assertEquals(2, report.getInt("schemaVersion"))
        assertEquals(context.packageName, report.getString("packageName"))
        val event = report.getJSONArray("events").getJSONObject(0)
        assertEquals("JAVA_KOTLIN", event.getString("category"))
        assertEquals(7, event.getInt("siteId"))
        assertEquals("fixture.Operation.run", event.getString("symbolName"))
        assertEquals("TEXT", event.getString("resultKind"))
        assertTrue(event.has("durationNanos"))
        assertTrue(!event.has("argumentDigests"))
        assertTrue(!event.has("returnDigest"))
        assertTrue(!report.toString().contains("fixture-result"))
    }
}
