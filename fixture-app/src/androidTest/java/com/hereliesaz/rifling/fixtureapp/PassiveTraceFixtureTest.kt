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
        val report = JSONObject(String(output.toByteArray(), Charsets.UTF_8))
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
    @Test
    fun debugFixtureEmitsVersionFiveOnlyAfterExplicitValueAndCorrelationOptIn() {
        assumeTrue("Version-5 producer execution is exercised only in the debuggable fixture", BuildConfig.BUILD_TYPE == "debug")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recorder = PassiveTrace.start(context, false, true)
        val site = PassiveTrace.Site(PassiveTrace.Category.JAVA_KOTLIN, 8, "fixture.Correlated.run")
        val argument = "fixture-private-argument"
        val returned = "fixture-private-return"

        val result = recorder.correlated(41) {
            recorder.observeValues(site, arrayOf<Any?>(argument), java.util.concurrent.Callable { returned })
        }

        assertEquals(returned, result)
        recorder.stop()
        assertTrue(recorder.isReady())
        val output = ByteArrayOutputStream()
        recorder.writeReport(output)
        val json = output.toString(Charsets.UTF_8.name())
        val report = JSONObject(json)
        assertEquals(5, report.getInt("schemaVersion"))
        assertTrue(report.getBoolean("valuesObserved"))
        val event = report.getJSONArray("events").getJSONObject(0)
        assertEquals(41, event.getInt("correlationId"))
        assertEquals(1, event.getJSONArray("argumentDigests").length())
        assertTrue(event.getJSONArray("argumentDigests").getString(0).matches(Regex("[a-f0-9]{16}")))
        assertTrue(event.getString("returnDigest").matches(Regex("[a-f0-9]{16}")))
        assertTrue(!json.contains(argument))
        assertTrue(!json.contains(returned))
    }
}
