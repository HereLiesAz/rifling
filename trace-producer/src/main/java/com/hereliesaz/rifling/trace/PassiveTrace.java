package com.hereliesaz.rifling.trace;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.SystemClock;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Explicit in-process observation for a cooperating debug application.
 * No hooks, reflection, remote commands, or argument/return payloads are collected.
 * The owner creates one recorder for an opted-in run, stops it, then exports to a
 * user-selected document. Operations execute on their original threads exactly once.
 */
public final class PassiveTrace {
    public static final int MAX_EVENTS = 1024;
    private static final int MAX_DOCUMENT_BYTES = 512 * 1024;
    private static final int MAX_STACK_DEPTH = 32;
    private static final int MAX_STACK_FRAMES = 256;
    private static final Pattern IDENTIFIER =
        Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*");

    private static final Pattern FRAME_SYMBOL = Pattern.compile(
        "[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*\\.(?:[A-Za-z_$][A-Za-z0-9_$]*|<init>|<clinit>)");

    public enum Category {
        JAVA_KOTLIN, NATIVE, FLUTTER, NETWORK, INTENT, BROADCAST, SERVICE,
        LOG, EXCEPTION, FILE, DATABASE, CALL_STACK
    }

    /** Static developer-assigned identity. Never construct names from user data. */
    public static final class Site {
        private final Category category;
        private final int id;
        private final String symbol;
        public Site(Category category, int id, String symbol) {
            if (category == null || id < 0 || (symbol != null &&
                (symbol.length() > 160 || !IDENTIFIER.matcher(symbol).matches()))) {
                throw new IllegalArgumentException("Invalid static trace site");
            }
            this.category = category;
            this.id = id;
            this.symbol = symbol;
        }
    }

    private static final class Event {
        final int index;
        final long start;
        final JsonObject metadata;
        Event(int index, long start, JsonObject metadata) {
            this.index = index;
            this.start = start;
            this.metadata = metadata;
        }
    }

    private final String packageName;
    private final boolean captureStacks;
    private int retainedFrames;
    private final LongSupplier elapsedNanos;
    private final long startNanos;
    private final long startEpochMillis;
    private final List<Event> events = new ArrayList<>();
    private final Map<String, String> names = new HashMap<>();
    private final ThreadLocal<Integer> parent = new ThreadLocal<>();
    private boolean recording = true;
    private int inFlight;
    private long omitted;

    /**
     * Create a recorder only inside the caller's debuggable application.
     * The host must explicitly obtain operator consent before calling this method.
     */
    public static PassiveTrace start(Context context) {
        return start(context, false);
    }

    /** Opt in to structured current-thread entry and thrown-exception stacks. */
    public static PassiveTrace start(Context context, boolean captureStacks) {
        if ((context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
            throw new IllegalStateException("PassiveTrace requires a debuggable application");
        }
        return new PassiveTrace(context.getPackageName(), SystemClock::elapsedRealtimeNanos,
            System::currentTimeMillis, captureStacks);
    }

    /** Package-private deterministic clock seam for JVM tests. */
    PassiveTrace(String packageName, LongSupplier elapsedNanos, LongSupplier epochMillis) {
        this(packageName, elapsedNanos, epochMillis, false);
    }

    PassiveTrace(String packageName, LongSupplier elapsedNanos, LongSupplier epochMillis,
                 boolean captureStacks) {
        this.captureStacks = captureStacks;
        if (packageName == null || packageName.length() > 255 || !IDENTIFIER.matcher(packageName).matches()) {
            throw new IllegalArgumentException("Invalid package name");
        }
        this.packageName = packageName;
        this.elapsedNanos = elapsedNanos;
        this.startNanos = elapsedNanos.getAsLong();
        this.startEpochMillis = epochMillis.getAsLong();
        if (startNanos < 0 || startEpochMillis < startNanos / 1_000_000L || startEpochMillis <= 0) {
            throw new IllegalArgumentException("Invalid clock origin");
        }
    }

    /**
     * Observe a synchronous operation without changing its arguments, return value,
     * exception identity or thread. Count is supplied statically; values are never inspected.
     * Nested observed calls on the same thread have explicit parent event indices.
     */
    public <T> T observe(Site site, int argumentCount, Callable<T> operation) throws Exception {
        return observeInternal(site, argumentCount, operation, false);
    }

    /** Observe a void operation, distinguishing void from a null return. */
    public void observeVoid(Site site, int argumentCount, Runnable operation) {
        try {
            observeInternal(site, argumentCount, () -> { operation.run(); return null; }, true);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Exception impossible) {
            throw new AssertionError(impossible);
        }
    }

    private <T> T observeInternal(Site site, int argumentCount, Callable<T> operation, boolean isVoid)
            throws Exception {
        Integer previous = parent.get();
        Event event = begin(site, argumentCount, previous);
        if (event == null) return operation.call();
        parent.set(event.index);
        String outcome = "FAILURE";
        String result = null;
        try {
            T value = operation.call();
            result = isVoid ? "VOID" : kind(value);
            outcome = "SUCCESS";
            return value;
        } catch (CancellationException cancelled) {
            outcome = "CANCELLED";
            captureException(event, cancelled);
            throw cancelled;
        } catch (Exception | Error failure) {
            captureException(event, failure);
            throw failure;
        } finally {
            if (previous == null) parent.remove(); else parent.set(previous);
            complete(event, outcome, result);
        }
    }

    /** Reserve indices in entry order rather than completion order, preserving nested links. */
    private synchronized Event begin(Site site, int argumentCount, Integer previous) {
        if (!recording) return null;
        if (site == null || argumentCount < 0 || argumentCount > 255 || events.size() >= MAX_EVENTS) {
            omitted++;
            return null;
        }
        String key = site.category.name() + ":" + site.id;
        String known = names.get(key);
        if (known != null && site.symbol != null && !known.equals(site.symbol)) {
            omitted++;
            return null;
        }
        if (site.symbol != null) names.put(key, site.symbol);
        long now = elapsedNanos.getAsLong();
        JsonObject metadata = new JsonObject();
        metadata.addProperty("category", site.category.name());
        metadata.addProperty("siteId", site.id);
        metadata.addProperty("elapsedNanos", Math.max(0L, now - startNanos));
        metadata.addProperty("argumentCount", argumentCount);
        if (site.symbol != null) metadata.addProperty("symbolName", site.symbol);
        if (previous != null) metadata.addProperty("parentEventIndex", previous);
        if (captureStacks) {
            try {
                metadata.add("entryStack", structuredStack(new Throwable().getStackTrace(), true));
            } catch (RuntimeException ignored) {
                // Optional diagnostic metadata must not suppress the original operation.
            }
        }
        Event event = new Event(events.size(), now, metadata);
        events.add(event);
        inFlight++;
        return event;
    }

    private synchronized void complete(Event event, String outcome, String result) {
        event.metadata.addProperty("durationNanos", Math.max(0L, elapsedNanos.getAsLong() - event.start));
        event.metadata.addProperty("outcome", outcome);
        if (result != null) event.metadata.addProperty("resultKind", result);
        inFlight--;
    }

    /** Record only the supplied throwable's frame metadata, not its message or cause chain. */
    private synchronized void captureException(Event event, Throwable failure) {
        if (!captureStacks) return;
        try {
            event.metadata.add("exceptionStack", structuredStack(failure.getStackTrace(), false));
        } catch (Throwable ignored) {
            // Preserve the original failure even if a custom throwable throws from getStackTrace.
        }
    }

    /**
     * Preserve innermost-first frame order. Exclude leading recorder frames only for entry
     * snapshots. Stop at unsupported symbols or the shared budget, rather than invent adjacency.
     * Called under the recorder lock; no arbitrary text, paths or thread names are retained.
     */
    private JsonObject structuredStack(StackTraceElement[] source, boolean entry) {
        JsonArray frames = new JsonArray();
        int cursor = 0;
        if (entry) {
            while (cursor < source.length && source[cursor].getClassName().equals(PassiveTrace.class.getName())) cursor++;
        }
        while (cursor < source.length && frames.size() < MAX_STACK_DEPTH && retainedFrames < MAX_STACK_FRAMES) {
            StackTraceElement frame = source[cursor];
            String symbol = frame.getClassName() + "." + frame.getMethodName();
            if (symbol.length() > 160 || !FRAME_SYMBOL.matcher(symbol).matches()) break;
            JsonObject row = new JsonObject();
            row.addProperty("symbol", symbol);
            if (frame.getLineNumber() >= 0) row.addProperty("lineNumber", frame.getLineNumber());
            frames.add(row);
            retainedFrames++;
            cursor++;
        }
        JsonObject stack = new JsonObject();
        stack.add("frames", frames);
        stack.addProperty("truncated", cursor < source.length);
        return stack;
    }

    /** Only the coarse return category is recorded, never content or toString(). */
    private static String kind(Object value) {
        if (value == null) return "NULL";
        if (value instanceof Boolean) return "BOOLEAN";
        if (value instanceof Number) return "NUMBER";
        if (value instanceof CharSequence || value instanceof Character) return "TEXT";
        if (value instanceof byte[]) return "BYTES";
        return "OBJECT";
    }

    /** Stop accepting new events; existing synchronous operations finish normally. */
    public synchronized void stop() { recording = false; }

    /** True when a stopped report can be exported without incomplete events. */
    public synchronized boolean isReady() { return !recording && inFlight == 0; }

    /** Number of attempted observations omitted because of limits or invalid/conflicting metadata. */
    public synchronized long omittedCount() { return omitted; }

    /**
     * Write a completed version-2 report, or version 3 when stacks are enabled. The caller owns the stream and must choose
     * its destination explicitly. No network or automatic export is performed.
     */
    public void writeReport(OutputStream output) throws IOException {
        byte[] document;
        synchronized (this) {
            if (!isReady()) throw new IllegalStateException("Stop and finish pending observations first");
            JsonObject report = new JsonObject();
            report.addProperty("schemaVersion", captureStacks ? 3 : 2);
            report.addProperty("packageName", packageName);
            report.addProperty("startedAtEpochMillis", startEpochMillis);
            report.addProperty("startedAtElapsedRealtimeMillis", startNanos / 1_000_000L);
            JsonArray rows = new JsonArray();
            for (Event event : events) rows.add(event.metadata);
            report.add("events", rows);
            document = report.toString().getBytes(StandardCharsets.UTF_8);
            if (document.length > MAX_DOCUMENT_BYTES) throw new IOException("Trace exceeds import limit");
        }
        output.write(document);
    }
}
