package com.hereliesaz.rifling.fixtureapp

/**
 * A non-manifest class kept by a narrowly scoped allow-obfuscation rule: R8 must retain the type and member for
 * ground-truth retracing, but may rename both in obfuscatedRelease. Its original
 * name and method names are the ground truth a future retrace/deobfuscation fixture test compares the real
 * build's mapping.txt against; this class does nothing else.
 */
class ObfuscationTarget {
    fun sumOfSquares(a: Int, b: Int): Int = a * a + b * b
}
