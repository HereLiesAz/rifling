package com.azzahid.jezail.core.data.models

/**
 * The operator's own hook script for call capture. Frida 17 has no bundled Java bridge, so the app cannot compile arbitrary scripts on
 * the phone; instead the capture bundle exposes a frozen `rifling` object (Java bridge, `emit`, `clip`, `show`, `warn`, `config`) and
 * this script is appended after it, so it runs as plain JavaScript with those helpers. It runs inside the recorded app, as the
 * operator's code; its events still pass through the same line parser, caps and redaction as the bundle's own.
 */
object FridaExtension {
    const val MAX_CHARS = 64 * 1024

    /** Why [text] cannot be saved, or null. A blank script is allowed: it means "no extension". */
    fun problem(text: String): String? = when {
        text.length > MAX_CHARS -> "The script is longer than $MAX_CHARS characters."
        '\u0000' in text -> "The script contains a NUL character."
        else -> null
    }

    /** The bundle, then the script after a statement break. The script is returned untouched (apart from the join) when it is blank. */
    fun compose(bundle: String, extension: String, enabled: Boolean): String {
        if (!enabled || extension.isBlank()) return bundle
        require(problem(extension) == null) { problem(extension)!! }
        return bundle.trimEnd() + "\n;\n// ---- operator script ----\n" + extension.trimEnd() + "\n"
    }

    const val EXAMPLE = """// Runs inside the recorded app after the capture bundle. `rifling` has: Java, emit, clip, show, warn, config.
rifling.Java.perform(() => {
  const Log = rifling.Java.use("android.util.Log");
  Log.i.overload("java.lang.String", "java.lang.String").implementation = function (tag, msg) {
    rifling.emit({ k: "java", cls: "android.util.Log", m: "i", args: [rifling.clip(tag), rifling.clip(msg)] });
    return this.i(tag, msg);
  };
});
"""
}
