# Passive instrumentation producer

The `trace-producer` Android library is intended for a developer's own cooperating debug application. Include the module in that application's Gradle project and add `debugImplementation(project(":trace-producer"))`. Keep the integration code in the debug source set. The library refuses to start in a non-debuggable application; it has no manifest permissions, listener, reflection or injection mechanism. Start it only after the operator explicitly opts in. There is no automatic instrumentation on opening Rifling's recorder.

The public `PassiveTrace.start(context)` factory captures the application's package and Android monotonic and wall-clock origins. Define stable static Site constants in the instrumented source. `Site.intent`, `broadcast`, `service`, `file`, `database` and `network` build a site of that category (the same validation as the constructor); the other categories use `new Site(Category.X, id, symbol)`. Wrap synchronous operations with observe(site, argumentCount, operation) or observeVoid. The original operation executes once on the caller's thread; its return value and exception propagate unchanged. The producer records a coarse return kind, static argument count, start offset, duration, outcome and same-thread parent event index. By default it does not read argument contents, exception messages, return contents or raw stack strings. A host can opt in with `PassiveTrace.start(context, captureStacks, observeValues)` and call `observeValues(site, new Object[]{...}, operation)`: the producer then records a short one-way digest of each argument the host passes and of the return value (never the values), and `correlated(id, block)` tags the events started inside a block with an app-assigned correlation identifier. These produce a version-5 report; see [trace format](trace-format.md). Digests of low-entropy values can be guessed, so pass only values you are willing to expose that way. Inside an observed `NETWORK` operation, `annotateNetwork(httpStatus, bytesTransferred)` records the two numbers the host measured (status 100 to 599, a non-negative byte count) and nothing else: no URL, header, body or host name. Calls outside an observed network operation, with a non-network site or with out-of-range values are refused and counted as omitted. No asynchronous causation is inferred. The categories describe the developer-supplied operation, not automatically discovered behavior.

For example, in an authorized debug build:

```kotlin
val trace = PassiveTrace.start(context) // following explicit operator opt-in
val site = PassiveTrace.Site(PassiveTrace.Category.JAVA_KOTLIN, 1, "example.calculate")
val result = trace.observe(site, 1) { calculate(42) }
// When the operator stops recording:
trace.stop()
if (trace.isReady) {
    // Supply the stream from a user-selected CreateDocument destination.
    outputStream.use { trace.writeReport(it) }
}
```

Wait for existing operations to finish before exporting; isReady is a nonblocking readiness check. Stop accepts no further events. The bounded producer retains up to 1024 events, and omittedCount exposes events rejected by capacity or invalid/conflicting metadata. The trace document does not represent omitted events; display that count separately. The output limit is 512 KiB. Import the resulting document into a stopped, unexported Rifling session for the same package. The imported report remains a developer claim, not proof of execution or completed testing.

The module is not bundled in Rifling's production runtime. The app's instrumentation tests depend on it for end-to-end format verification; its own JVM tests run in the existing Android CI job. No active method invocation, arbitrary app hooks, Frida script generation or remote execution is implemented by this library. Active invocation is a separate future capability for explicit developer-defined test operations.

## Optional stack capture

Use `PassiveTrace.start(context, true)` after a separate explicit opt-in for stack collection. This enables version 3. The producer snapshots the calling thread at method entry, removing leading recorder frames, and records the frame metadata of exceptions or cancellations crossing the observed synchronous call. It records symbol and available line number only. The exception stack is the throwable's supplied stack, which may reflect construction rather than the throw point. No exception messages, cause chains, file names, thread names or values are retained. Stacks preserve frame order and explicitly mark truncation. The producer retains at most 32 frames per snapshot and 256 frames across the report. It stops at unsupported frame identifiers rather than silently joining nonadjacent frames. Capture has overhead; it is disabled by default. Export remains explicit and the original application operation is not retried. Native/Flutter unwinding and uninstrumented-process stack capture are not implemented.
