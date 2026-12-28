package com.hereliesaz.rifling.fixtureapp

/**
 * A plain, non-manifest class (R8 is free to rename it and its members in the obfuscatedRelease build type,
 * unlike FixtureActivity, which the manifest references by name and R8's default rules keep). Its original
 * name and method names are the ground truth a future retrace/deobfuscation fixture test compares the real
 * build's mapping.txt against; this class does nothing else.
 */
class ObfuscationTarget {
    fun sumOfSquares(a: Int, b: Int): Int = a * a + b * b
}
