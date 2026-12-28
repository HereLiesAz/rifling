package com.hereliesaz.rifling.fixturenative

/**
 * A deliberately plain, never-obfuscated native fixture (see `fixture.c`): a known ELF export/symbol shape for a
 * future collector test to assert against exactly. Not depended on by `:app`. Unverified here: this session has no
 * Android SDK, NDK or device to build or run it; only the module's own files were written and reviewed by hand.
 */
object FixtureNative {
    @JvmStatic
    external fun add(a: Int, b: Int): Int

    @JvmStatic
    external fun version(): Int

    fun load(): Boolean = runCatching { System.loadLibrary("rifling_fixture") }.isSuccess
}
