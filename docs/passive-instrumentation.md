# Passive instrumentation producer

The `trace-producer` Android library is intended for a developer's own cooperating debug application. Include the module in that application's Gradle project and add `debugImplementation(project(":trace-producer"))`. Keep the integration code in the debug source set. The library refuses to start in a non-debuggable application; it has no manifest permissions, listener, reflection or injection mechanism. Start it only after the operator explicitly opts in. There is no automatic instrumentation on opening Rifling's recorder.

The public `PassiveTrace.start(context)` factory captures the application's package and Android monotonic and wall-clock origins. Define stable static Site constants in the instrumented source. Wrap synchronous operations with observe(site, argumentCount, operation) or observeVoid. The original operation executes once on the caller's thread; its return value and exception propagate unchanged. The producer records a coarse return kind, static argument count, start offset, duration, outcome and same-thread parent event index. It does not read argument contents, exception messages, return contents or stack strings. No asynchronous causation is inferred. The categories describe the developer-supplied operation, not automatically discovered behavior.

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

Wait for existing operations to finish before exporting; isReady is a nonblocking readiness check. Stop accepts no further events. The bounded producer retains up to 1024 events, and omittedCount exposes events rejected by capacity or invalid/conflicting metadata. The version-2 document does not represent omitted events; display that count separately. The output limit is 512 KiB. Import the resulting document into a stopped, unexported Rifling session for the same package. The imported report remains a developer claim, not proof of execution or completed testing.

The module is not bundled in Rifling's production runtime. The app's instrumentation tests depend on it for end-to-end format verification; its own JVM tests run in the existing Android CI job. No active method invocation, arbitrary app hooks, Frida script generation or remote execution is implemented by this library. Active invocation is a separate future capability for explicit developer-defined test operations.
