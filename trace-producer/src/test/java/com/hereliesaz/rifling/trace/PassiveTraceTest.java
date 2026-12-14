package com.hereliesaz.rifling.trace;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;

public class PassiveTraceTest {
    private static final PassiveTrace.Site OUTER = new PassiveTrace.Site(
        PassiveTrace.Category.JAVA_KOTLIN, 1, "example.outer");
    private static final PassiveTrace.Site INNER = new PassiveTrace.Site(
        PassiveTrace.Category.DATABASE, 2, "example.inner");

    private PassiveTrace recorder() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        return new PassiveTrace("example.app", () -> clock.getAndAdd(10L), () -> 1000L);
    }

    private String export(PassiveTrace trace) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        trace.writeReport(output);
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private JsonArray rows(PassiveTrace trace) throws Exception {
        return JsonParser.parseString(export(trace)).getAsJsonObject().getAsJsonArray("events");
    }

    @Test public void nestedCallsKeepEntryOrderAndDoNotRetainValues() throws Exception {
        PassiveTrace trace = recorder();
        String privateValue = "private-value-not-for-the-report";
        AtomicInteger calls = new AtomicInteger();
        String returned = trace.observe(OUTER, 1, () ->
            trace.observe(INNER, 2, () -> { calls.incrementAndGet(); return privateValue; }));
        trace.stop();
        assertSame(privateValue, returned);
        assertEquals(1, calls.get());
        assertFalse(export(trace).contains(privateValue));
        JsonArray rows = rows(trace);
        assertEquals(2, rows.size());
        JsonObject outer = rows.get(0).getAsJsonObject();
        JsonObject inner = rows.get(1).getAsJsonObject();
        assertFalse(outer.has("parentEventIndex"));
        assertEquals(0, inner.get("parentEventIndex").getAsInt());
        assertEquals(10L, outer.get("elapsedNanos").getAsLong());
        assertEquals(30L, outer.get("durationNanos").getAsLong());
        assertEquals(10L, inner.get("durationNanos").getAsLong());
        assertEquals("TEXT", inner.get("resultKind").getAsString());
        assertEquals(2, inner.get("argumentCount").getAsInt());
    }

    @Test public void exceptionsAreRethrownUnchangedAndVoidIsDistinct() throws Exception {
        PassiveTrace trace = recorder();
        Exception failure = new Exception("private exception text");
        Exception seen = assertThrows(Exception.class, () -> trace.observe(OUTER, 0, () -> {
            throw failure;
        }));
        assertSame(failure, seen);
        CancellationException cancellation = new CancellationException("private cancellation");
        assertSame(cancellation, assertThrows(CancellationException.class,
            () -> trace.observe(OUTER, 0, () -> { throw cancellation; })));
        trace.observeVoid(INNER, 0, () -> {});
        trace.observe(INNER, 0, () -> null);
        trace.stop();
        JsonArray rows = rows(trace);
        assertEquals("FAILURE", rows.get(0).getAsJsonObject().get("outcome").getAsString());
        assertEquals("CANCELLED", rows.get(1).getAsJsonObject().get("outcome").getAsString());
        assertEquals("VOID", rows.get(2).getAsJsonObject().get("resultKind").getAsString());
        assertEquals("NULL", rows.get(3).getAsJsonObject().get("resultKind").getAsString());
        assertFalse(export(trace).contains("private"));
        assertFalse(rows.get(0).getAsJsonObject().has("resultKind"));
    }

    @Test public void stopWaitsForExistingCallsWithoutBlockingTheCaller() throws Exception {
        PassiveTrace trace = recorder();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FutureTask<Integer> worker = new FutureTask<>(() -> trace.observe(OUTER, 0, () -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Test timeout");
            return 17;
        }));
        Thread thread = new Thread(worker);
        thread.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            trace.observe(INNER, 0, () -> 23);
            trace.stop();
            assertFalse(trace.isReady());
            assertThrows(IllegalStateException.class, () -> export(trace));
            assertEquals(Integer.valueOf(29), trace.observe(INNER, 0, () -> 29));
        } finally { release.countDown(); }
        assertEquals(Integer.valueOf(17), worker.get(5, TimeUnit.SECONDS));
        assertTrue(trace.isReady());
        JsonArray rows = rows(trace);
        assertEquals(2, rows.size());
        assertFalse(rows.get(1).getAsJsonObject().has("parentEventIndex"));
    }

    @Test public void optInCapturesEntryAndExceptionFramesWithoutPayloads() throws Exception {
        AtomicLong clock = new AtomicLong(1_000_000L);
        PassiveTrace trace = new PassiveTrace("example.app", () -> clock.getAndAdd(10L), () -> 1000L, true);
        Exception failure = new Exception("do-not-export-message");
        failure.setStackTrace(new StackTraceElement[] {
            new StackTraceElement("example.Work", "fail", "do-not-export-file", 17),
            new StackTraceElement("example.Main", "run", "do-not-export-file", 42)
        });
        assertSame(failure, assertThrows(Exception.class, () -> trace.observe(OUTER, 0, () -> { throw failure; })));
        trace.stop();
        String document = export(trace);
        assertFalse(document.contains("do-not-export"));
        assertEquals(3, JsonParser.parseString(document).getAsJsonObject().get("schemaVersion").getAsInt());
        JsonObject event = rows(trace).get(0).getAsJsonObject();
        JsonArray entry = event.getAsJsonObject("entryStack").getAsJsonArray("frames");
        assertTrue(entry.size() > 0);
        assertFalse(entry.get(0).getAsJsonObject().get("symbol").getAsString().startsWith("com.hereliesaz.rifling.trace.PassiveTrace."));
        JsonObject stack = event.getAsJsonObject("exceptionStack");
        JsonArray frames = stack.getAsJsonArray("frames");
        assertEquals(2, frames.size());
        assertEquals("example.Work.fail", frames.get(0).getAsJsonObject().get("symbol").getAsString());
        assertEquals(17, frames.get(0).getAsJsonObject().get("lineNumber").getAsInt());
        assertEquals("example.Main.run", frames.get(1).getAsJsonObject().get("symbol").getAsString());
        assertFalse(stack.get("truncated").getAsBoolean());
    }

    @Test public void customThrowableCannotReplaceOriginalFailureDuringStackCapture() throws Exception {
        AtomicLong clock = new AtomicLong(1_000_000L);
        PassiveTrace trace = new PassiveTrace("example.app", () -> clock.getAndAdd(10L), () -> 1000L, true);
        Exception original = new Exception("original") {
            @Override public StackTraceElement[] getStackTrace() {
                throw new AssertionError("stack access failed");
            }
        };
        assertSame(original, assertThrows(Exception.class,
            () -> trace.observe(OUTER, 0, () -> { throw original; })));
        trace.stop();
        JsonObject event = rows(trace).get(0).getAsJsonObject();
        assertEquals("FAILURE", event.get("outcome").getAsString());
        assertFalse(event.has("exceptionStack"));
    }

    @Test public void stackCaptureIsOffByDefaultAndBudgetIsExplicit() throws Exception {
        PassiveTrace legacy = recorder();
        legacy.observe(OUTER, 0, () -> 1);
        legacy.stop();
        assertFalse(rows(legacy).get(0).getAsJsonObject().has("entryStack"));
        AtomicLong clock = new AtomicLong(1_000_000L);
        PassiveTrace trace = new PassiveTrace("example.app", () -> clock.getAndAdd(10L), () -> 1000L, true);
        for (int i = 0; i < 300; i++) trace.observe(OUTER, 0, () -> 1);
        trace.stop();
        int frames = 0;
        boolean truncated = false;
        for (var row : rows(trace)) {
            JsonObject stack = row.getAsJsonObject().getAsJsonObject("entryStack");
            frames += stack.getAsJsonArray("frames").size();
            truncated |= stack.get("truncated").getAsBoolean();
        }
        assertTrue(frames <= 256);
        assertTrue(truncated);
    }

    @Test public void limitAndConflictingNamesNeverSuppressOperations() throws Exception {
        PassiveTrace trace = recorder();
        AtomicInteger calls = new AtomicInteger();
        trace.observe(OUTER, 0, calls::incrementAndGet);
        PassiveTrace.Site conflicting = new PassiveTrace.Site(
            PassiveTrace.Category.JAVA_KOTLIN, 1, "example.conflict");
        trace.observe(conflicting, 0, calls::incrementAndGet);
        for (int i = 0; i < 1024; i++) trace.observe(OUTER, 0, calls::incrementAndGet);
        trace.stop();
        assertEquals(1026, calls.get());
        assertEquals(1024, rows(trace).size());
        assertEquals(2L, trace.omittedCount());
        assertFalse(export(trace).contains("example.conflict"));
    }
}
