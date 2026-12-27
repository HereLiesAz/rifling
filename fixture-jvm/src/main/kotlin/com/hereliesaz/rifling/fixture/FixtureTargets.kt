package com.hereliesaz.rifling.fixture

/**
 * A deliberately plain, never-obfuscated class: known method and field names/signatures for a collector test to
 * assert against exactly. Every member's name and signature is part of the fixture's contract; renaming one is a
 * breaking change to whatever test reads it by name.
 */
class PlainTarget {
    var counter: Int = 0
        private set

    fun increment(): Int {
        counter += 1
        return counter
    }

    fun reset() {
        counter = 0
    }

    companion object {
        const val FIXTURE_NAME = "PlainTarget"
    }
}

/** A second class, so a fixture test can also assert on cross-class references and on more than one definition. */
class LinkedTarget(private val target: PlainTarget) {
    fun bump(times: Int): Int {
        require(times >= 0) { "times must not be negative" }
        repeat(times) { target.increment() }
        return target.counter
    }
}
