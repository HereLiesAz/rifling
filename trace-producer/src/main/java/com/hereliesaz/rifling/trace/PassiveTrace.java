package com.hereliesaz.rifling.trace;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.SystemClock;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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
 * No hooks, reflection or remote commands. Argument and return values are never collected unless the
 * host explicitly opts in with {@link #start(Context, boolean, boolean)}; then only short one-way digests
 * of the values the host passes to {@link #observeValues} are recorded, never the values.
 * The owner creates one recorder for an opted-in run, stops it, then exports to a
 * user-selected document. Operations execute on their original threads exactly once.
 */
public final class PassiveTrace {
    public static final int MAX_EVENTS = 1024;
    static final int MAX_DIGESTS = 16;
    private static final int MAX_DIGEST_INPUT = 4096;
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

        /** Named factories so a call site states its category; each is exactly {@code new Site(category, id, symbol)}. */
        public static Site intent(int id, String symbol) { return new Site(Category.INTENT, id, symbol); }
        public static Site broadcast(int id, String symbol) { return new Site(Category.BROADCAST, id, symbol); }
        public static Site service(int id, String symbol) { return new Site(Category.SERVICE, id, symbol); }
        public static Site file(int id, String symbol) { return new Site(Category.FILE, id, symbol); }
        public static Site database(int id, String symbol) { return new Site(Category.DATABASE, id, symbol); }
        public static Site network(int id, String symbol) { return new Site(Category.NETWORK, id, symbol); }
    }

    private static final class Event {
        final int index;
        final long start;
        final JsonObject metadata;
        final Category category;
        Event(int index, long start, JsonObject metadata, Category category) {
            this.index = index;
            this.start = start;
            this.metadata = metadata;
            this.category = category;
        }
    }

    private final String packageName;
    private final boolean captureStacks;
    private final boolean observeValues;
    private boolean usesV5;
    private final ThreadLocal<Integer> correlation = new ThreadLocal<>();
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

    /**
     * Opt in to stacks and/or value digests. With {@code observeValues}, {@link #observeValues} records a
     * 64-bit truncated SHA-256 digest of each argument and of the return value. Digests are one-way but short and
     * unsalted: a low-entropy value (a small number, a boolean, a short PIN) can be guessed from its digest.
     * Pass only values you are willing to expose that way.
     */
    public static PassiveTrace start(Context context, boolean captureStacks, boolean observeValues) {
        if ((context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
            throw new IllegalStateException("PassiveTrace requires a debuggable application");
        }
        return new PassiveTrace(context.getPackageName(), SystemClock::elapsedRealtimeNanos,
            System::currentTimeMillis, captureStacks, observeValues);
    }

    /** Package-private deterministic clock seam for JVM tests. */
    PassiveTrace(String packageName, LongSupplier elapsedNanos, LongSupplier epochMillis) {
        this(packageName, elapsedNanos, epochMillis, false, false);
    }

    PassiveTrace(String packageName, LongSupplier elapsedNanos, LongSupplier epochMillis,
                 boolean captureStacks) {
        this(packageName, elapsedNanos, epochMillis, captureStacks, false);
    }

    PassiveTrace(String packageName, LongSupplier elapsedNanos, LongSupplier epochMillis,
                 boolean captureStacks, boolean observeValues) {
        this.captureStacks = captureStacks;
        this.observeValues = observeValues;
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
        return observeInternal(site, argumentCount, operation, false, null, false);
    }

    /**
     * Like {@link #observe} for hosts that opted in to value digests: records a digest of each supplied argument and
     * of the return value. Without the opt-in this behaves exactly like {@code observe(site, arguments.length, ...)}.
     * At most 16 arguments are digested; more are counted only. The operation runs once, unchanged.
     */
    public <T> T observeValues(Site site, Object[] arguments, Callable<T> operation) throws Exception {
        int count = arguments == null ? 0 : arguments.length;
        String[] digests = null;
        if (observeValues && arguments != null && count <= MAX_DIGESTS) {
            digests = new String[count];
            for (int i = 0; i < count; i++) digests[i] = digest(arguments[i]);
        }
        return observeInternal(site, count, operation, false, digests, true);
    }

    /**
     * From inside an observed {@link Category#NETWORK} operation, record the HTTP status and the byte count the host
     * measured. Only these two numbers are kept: no URL, header, body or host name. Calls outside an observed network
     * operation, with a non-NETWORK site, or with out-of-range values are counted as omitted and change nothing.
     */
    public synchronized void annotateNetwork(int httpStatus, long bytesTransferred) {
        Integer current = parent.get();
        if (!recording || current == null || current < 0 || current >= events.size()) {
            omitted++;
            return;
        }
        Event event = events.get(current);
        if (event.category != Category.NETWORK || httpStatus < 100 || httpStatus > 599 || bytesTransferred < 0
                || event.metadata.has("httpStatus")) {
            omitted++;
            return;
        }
        event.metadata.addProperty("httpStatus", httpStatus);
        event.metadata.addProperty("bytesTransferred", bytesTransferred);
    }

    /**
     * Mark every event started inside {@code block} on this thread with a host-assigned correlation identifier,
     * for example one per user action or request. The identifier is the host's assertion; it is not verified.
     */
    public <T> T correlated(int correlationId, Callable<T> block) throws Exception {
        if (correlationId < 0) throw new IllegalArgumentException("Invalid correlation identifier");
        Integer previous = correlation.get();
        correlation.set(correlationId);
        try {
            return block.call();
        } finally {
            if (previous == null) correlation.remove(); else correlation.set(previous);
        }
    }

    /** Observe a void operation, distinguishing void from a null return. */
    public void observeVoid(Site site, int argumentCount, Runnable operation) {
        try {
            observeInternal(site, argumentCount, () -> { operation.run(); return null; }, true, null, false);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Exception impossible) {
            throw new AssertionError(impossible);
        }
    }

    private <T> T observeInternal(Site site, int argumentCount, Callable<T> operation, boolean isVoid,
                                  String[] argumentDigests, boolean digestReturn) throws Exception {
        Integer previous = parent.get();
        Event event = begin(site, argumentCount, previous, argumentDigests);
        if (event == null) return operation.call();
        parent.set(event.index);
        String outcome = "FAILURE";
        String result = null;
        String returnDigest = null;
        try {
            T value = operation.call();
            result = isVoid ? "VOID" : kind(value);
            if (observeValues && digestReturn && !isVoid) returnDigest = digest(value);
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
            complete(event, outcome, result, returnDigest);
        }
    }

    /** Reserve indices in entry order rather than completion order, preserving nested links. */
    private synchronized Event begin(Site site, int argumentCount, Integer previous, String[] argumentDigests) {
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
        Integer correlationId = correlation.get();
        if (correlationId != null) {
            metadata.addProperty("correlationId", correlationId);
            usesV5 = true;
        }
        if (argumentDigests != null) {
            JsonArray digests = new JsonArray();
            for (String d : argumentDigests) digests.add(d);
            metadata.add("argumentDigests", digests);
            usesV5 = true;
        }
        if (captureStacks) {
            try {
                metadata.add("entryStack", structuredStack(new Throwable().getStackTrace(), true));
            } catch (RuntimeException ignored) {
                // Optional diagnostic metadata must not suppress the original operation.
            }
        }
        Event event = new Event(events.size(), now, metadata, site.category);
        events.add(event);
        inFlight++;
        return event;
    }

    private synchronized void complete(Event event, String outcome, String result, String returnDigest) {
        event.metadata.addProperty("durationNanos", Math.max(0L, elapsedNanos.getAsLong() - event.start));
        event.metadata.addProperty("outcome", outcome);
        if (result != null) event.metadata.addProperty("resultKind", result);
        if (returnDigest != null) {
            event.metadata.addProperty("returnDigest", returnDigest);
            usesV5 = true;
        }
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

    /** First 64 bits of SHA-256 over a type-tagged canonical form; objects contribute their class name only. */
    static String digest(Object value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            if (value == null) {
                md.update("NULL:".getBytes(StandardCharsets.UTF_8));
            } else if (value instanceof byte[]) {
                md.update("BYTES:".getBytes(StandardCharsets.UTF_8));
                md.update((byte[]) value);
            } else if (value instanceof Boolean || value instanceof Number
                    || value instanceof CharSequence || value instanceof Character) {
                String text = value.toString();
                if (text.length() > MAX_DIGEST_INPUT) text = text.substring(0, MAX_DIGEST_INPUT);
                md.update((kind(value) + ":").getBytes(StandardCharsets.UTF_8));
                md.update(text.getBytes(StandardCharsets.UTF_8));
            } else {
                md.update("OBJECT:".getBytes(StandardCharsets.UTF_8));
                md.update(value.getClass().getName().getBytes(StandardCharsets.UTF_8));
            }
            byte[] full = md.digest();
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) hex.append(String.format("%02x", full[i]));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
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
     * Write a completed version-2 report, version 3 when stacks are enabled, or version 5 when value digests or
     * correlation identifiers were recorded. The caller owns the stream and must choose
     * its destination explicitly. No network or automatic export is performed.
     */
    public void writeReport(OutputStream output) throws IOException {
        byte[] document;
        synchronized (this) {
            if (!isReady()) throw new IllegalStateException("Stop and finish pending observations first");
            JsonObject report = new JsonObject();
            int schema = usesV5 ? 5 : (captureStacks ? 3 : 2);
            report.addProperty("schemaVersion", schema);
            if (schema == 5 && observeValues) report.addProperty("valuesObserved", true);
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
