package com.hereliesaz.rifling.fixture

import org.junit.Assert.assertEquals
import org.junit.Test

/** Not a collector test: just proof this fixture module's own classes behave as their contract says. */
class FixtureTargetsTest {
    @Test fun `increment counts up from zero and reset returns to it`() {
        val target = PlainTarget()
        assertEquals(0, target.counter)
        assertEquals(1, target.increment())
        assertEquals(2, target.increment())
        target.reset()
        assertEquals(0, target.counter)
    }

    @Test fun `a linked target bumps the plain target it was given`() {
        val target = PlainTarget()
        val linked = LinkedTarget(target)
        assertEquals(3, linked.bump(3))
        assertEquals(3, target.counter)
    }

    @Test fun `bump refuses a negative count`() {
        val linked = LinkedTarget(PlainTarget())
        try {
            linked.bump(-1)
            throw AssertionError("expected an exception")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
