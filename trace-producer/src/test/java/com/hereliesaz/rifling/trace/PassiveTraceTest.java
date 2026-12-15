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

    private PassiveTrace valuesRecorder() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        return new PassiveTrace("example.app", () -> clock.getAndAdd(10L), () -> 1000L, false, true);
    }

    @Test public void valueDigestsAreRecordedOnlyWithTheOptIn() throws Exception {
        PassiveTrace off = recorder();
        off.observeValues(OUTER, new Object[] {"private-argument", 42}, () -> "private-result");
        off.stop();
        JsonObject doc = JsonParser.parseString(export(off)).getAsJsonObject();
        assertEquals(2, doc.get("schemaVersion").getAsInt());
        assertFalse(doc.has("valuesObserved"));
        JsonObject event = doc.getAsJsonArray("events").get(0).getAsJsonObject();
        assertEquals(2, event.get("argumentCount").getAsInt());
        assertFalse(event.has("argumentDigests"));
        assertFalse(event.has("returnDigest"));
    }

    @Test public void digestsReplaceValuesAndNeverRevealThem() throws Exception {
        PassiveTrace trace = valuesRecorder();
        trace.observeValues(OUTER, new Object[] {"private-argument", 42, null}, () -> "private-result");
        trace.stop();
        String text = export(trace);
        assertFalse(text.contains("private-argument"));
        assertFalse(text.contains("private-result"));
        JsonObject doc = JsonParser.parseString(text).getAsJsonObject();
        assertEquals(5, doc.get("schemaVersion").getAsInt());
        assertTrue(doc.get("valuesObserved").getAsBoolean());
        JsonObject event = doc.getAsJsonArray("events").get(0).getAsJsonObject();
        assertEquals(3, event.get("argumentCount").getAsInt());
        JsonArray digests = event.getAsJsonArray("argumentDigests");
        assertEquals(3, digests.size());
        for (int i = 0; i < 3; i++) assertTrue(digests.get(i).getAsString().matches("[a-f0-9]{16}"));
        assertTrue(event.get("returnDigest").getAsString().matches("[a-f0-9]{16}"));
        assertEquals("TEXT", event.get("resultKind").getAsString());
    }

    @Test public void digestsAreDeterministicTypeTaggedAndObjectsContributeOnlyTheirClass() {
        assertEquals(PassiveTrace.digest("a"), PassiveTrace.digest("a"));
        assertNotEquals(PassiveTrace.digest("1"), PassiveTrace.digest(1));
        assertNotEquals(PassiveTrace.digest(null), PassiveTrace.digest("null"));
        Object a = new Object() { @Override public String toString() { return "leaky-one"; } };
        Object b = new Object() { @Override public String toString() { return "leaky-two"; } };
        // Anonymous classes differ by class name, never by toString().
        assertNotEquals(PassiveTrace.digest(a), PassiveTrace.digest(b));
        // Two lists with different contents share a class and therefore a digest: contents are never read.
        assertEquals(PassiveTrace.digest(new java.util.ArrayList<String>(java.util.Arrays.asList("p"))),
            PassiveTrace.digest(new java.util.ArrayList<String>(java.util.Arrays.asList("q"))));
    }

    @Test public void voidOperationsHaveNoReturnDigest() throws Exception {
        PassiveTrace trace = valuesRecorder();
        trace.observeValues(OUTER, new Object[] {"x"}, () -> null);
        trace.observeVoid(INNER, 0, () -> { });
        trace.stop();
        JsonArray rows = rows(trace);
        assertTrue(rows.get(0).getAsJsonObject().has("returnDigest")); // a null return is a value (NULL)
        assertFalse(rows.get(1).getAsJsonObject().has("returnDigest"));
    }

    @Test public void correlationIdsMarkOnlyEventsStartedInsideTheBlock() throws Exception {
        PassiveTrace trace = recorder();
        trace.observe(OUTER, 0, () -> 1);
        trace.correlated(7, () -> {
            trace.observe(OUTER, 0, () -> 2);
            return trace.observe(INNER, 0, () -> 3);
        });
        trace.observe(OUTER, 0, () -> 4);
        trace.stop();
        JsonObject doc = JsonParser.parseString(export(trace)).getAsJsonObject();
        assertEquals(5, doc.get("schemaVersion").getAsInt());
        assertFalse(doc.has("valuesObserved"));
        JsonArray rows = doc.getAsJsonArray("events");
        assertFalse(rows.get(0).getAsJsonObject().has("correlationId"));
        assertEquals(7, rows.get(1).getAsJsonObject().get("correlationId").getAsInt());
        assertEquals(7, rows.get(2).getAsJsonObject().get("correlationId").getAsInt());
        assertFalse(rows.get(3).getAsJsonObject().has("correlationId"));
    }

    @Test public void correlationNestsAndRejectsNegativeIds() throws Exception {
        PassiveTrace trace = recorder();
        trace.correlated(1, () -> trace.correlated(2, () -> trace.observe(OUTER, 0, () -> 1)));
        trace.correlated(1, () -> trace.observe(OUTER, 0, () -> 1));
        trace.stop();
        JsonArray rows = rows(trace);
        assertEquals(2, rows.get(0).getAsJsonObject().get("correlationId").getAsInt());
        assertEquals(1, rows.get(1).getAsJsonObject().get("correlationId").getAsInt());
        try {
            trace.correlated(-1, () -> 0);
            fail("negative identifiers must be refused");
        } catch (IllegalArgumentException expected) { }
    }

    @Test public void documentsWithoutNewFeaturesKeepTheirOldVersion() throws Exception {
        PassiveTrace trace = valuesRecorder();
        trace.observe(OUTER, 1, () -> 1);
        trace.stop();
        assertEquals(2, JsonParser.parseString(export(trace)).getAsJsonObject().get("schemaVersion").getAsInt());
    }

    @Test public void moreThanTheDigestLimitAreCountedButNotDigested() throws Exception {
        PassiveTrace trace = valuesRecorder();
        Object[] many = new Object[PassiveTrace.MAX_DIGESTS + 1];
        java.util.Arrays.fill(many, "v");
        trace.observeValues(OUTER, many, () -> 1);
        trace.stop();
        JsonObject event = rows(trace).get(0).getAsJsonObject();
        assertEquals(PassiveTrace.MAX_DIGESTS + 1, event.get("argumentCount").getAsInt());
        assertFalse(event.has("argumentDigests"));
    }

    private static final PassiveTrace.Site NET = new PassiveTrace.Site(
        PassiveTrace.Category.NETWORK, 9, "example.net");

    @Test public void networkStatusAndBytesAreRecordedOnlyInsideAnObservedNetworkOperation() throws Exception {
        PassiveTrace trace = recorder();
        trace.observe(NET, 1, () -> {
            trace.annotateNetwork(204, 1234L);
            return "body-never-recorded";
        });
        trace.stop();
        String text = export(trace);
        assertFalse(text.contains("body-never-recorded"));
        JsonObject event = rows(trace).get(0).getAsJsonObject();
        assertEquals(204, event.get("httpStatus").getAsInt());
        assertEquals(1234L, event.get("bytesTransferred").getAsLong());
        assertEquals(0L, trace.omittedCount());
    }

    @Test public void networkAnnotationsOutsideTheirScopeAreRefusedAndCounted() throws Exception {
        PassiveTrace trace = recorder();
        trace.annotateNetwork(200, 1L);                         // no operation in flight
        trace.observe(OUTER, 0, () -> { trace.annotateNetwork(200, 1L); return 1; });  // wrong category
        trace.observe(NET, 0, () -> {
            trace.annotateNetwork(99, 1L);                      // status out of range
            trace.annotateNetwork(200, -1L);                    // negative bytes
            trace.annotateNetwork(200, 5L);                     // accepted
            trace.annotateNetwork(500, 6L);                     // a second annotation does not overwrite
            return 1;
        });
        trace.stop();
        JsonArray rows = rows(trace);
        assertFalse(rows.get(0).getAsJsonObject().has("httpStatus"));
        assertEquals(200, rows.get(1).getAsJsonObject().get("httpStatus").getAsInt());
        assertEquals(5L, rows.get(1).getAsJsonObject().get("bytesTransferred").getAsLong());
        assertEquals(5L, trace.omittedCount());
    }

    /** P2.4: no per-category wrapper is needed; the generic API records every category with its own site identity. */
    @Test public void everyCategoryIsObservableThroughTheGenericApi() throws Exception {
        PassiveTrace trace = recorder();
        PassiveTrace.Category[] all = PassiveTrace.Category.values();
        for (int i = 0; i < all.length; i++) {
            PassiveTrace.Site site = new PassiveTrace.Site(all[i], 100 + i, "example.category" + i);
            assertEquals("done", trace.observe(site, 0, () -> "done"));
        }
        trace.stop();
        JsonArray rows = rows(trace);
        assertEquals(all.length, rows.size());
        for (int i = 0; i < all.length; i++) {
            JsonObject row = rows.get(i).getAsJsonObject();
            assertEquals(all[i].name(), row.get("category").getAsString());
            assertEquals(100 + i, row.get("siteId").getAsInt());
            assertEquals("SUCCESS", row.get("outcome").getAsString());
        }
        assertEquals(12, all.length);
    }

    @Test public void namedSiteFactoriesCarryTheirCategoryAndValidateLikeTheConstructor() throws Exception {
        PassiveTrace trace = recorder();
        PassiveTrace.Site[] sites = {
            PassiveTrace.Site.intent(1, "example.Intent"), PassiveTrace.Site.broadcast(2, "example.Broadcast"),
            PassiveTrace.Site.service(3, "example.Service"), PassiveTrace.Site.file(4, "example.File"),
            PassiveTrace.Site.database(5, "example.Database"), PassiveTrace.Site.network(6, "example.Network")
        };
        String[] expected = {"INTENT", "BROADCAST", "SERVICE", "FILE", "DATABASE", "NETWORK"};
        for (PassiveTrace.Site site : sites) trace.observe(site, 0, () -> null);
        trace.stop();
        JsonArray rows = rows(trace);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], rows.get(i).getAsJsonObject().get("category").getAsString());
            assertEquals(i + 1, rows.get(i).getAsJsonObject().get("siteId").getAsInt());
        }
        try { PassiveTrace.Site.file(-1, "example.File"); fail("negative id accepted"); } catch (IllegalArgumentException expectedFailure) { }
        try { PassiveTrace.Site.file(1, "not a symbol!"); fail("invalid symbol accepted"); } catch (IllegalArgumentException expectedFailure) { }
    }
}
