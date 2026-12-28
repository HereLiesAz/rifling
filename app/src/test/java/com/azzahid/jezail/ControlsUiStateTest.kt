package com.azzahid.jezail

import com.azzahid.jezail.ui.model.ControlsUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * A device crash log showed equals calling copy(shot = null) == other.copy(shot = null), which re-invokes this
 * very equals on the copies with no base case: a guaranteed StackOverflowError on every comparison. The fix
 * compares every field directly; these tests would themselves overflow the stack if that regressed.
 */
class ControlsUiStateTest {
    @Test fun `two defaults are equal`() {
        assertEquals(ControlsUiState(), ControlsUiState())
    }

    @Test fun `differing text makes them unequal`() {
        assertNotEquals(ControlsUiState(text = "a"), ControlsUiState(text = "b"))
    }

    @Test fun `equal byte array contents compare equal even as different instances`() {
        val a = ControlsUiState(shot = byteArrayOf(1, 2, 3))
        val b = ControlsUiState(shot = byteArrayOf(1, 2, 3))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
    }

    @Test fun `differing byte array contents make them unequal`() {
        assertNotEquals(ControlsUiState(shot = byteArrayOf(1)), ControlsUiState(shot = byteArrayOf(2)))
    }

    @Test fun `one null shot and one non-null shot are unequal`() {
        assertNotEquals(ControlsUiState(shot = null), ControlsUiState(shot = byteArrayOf(1)))
        assertNotEquals(ControlsUiState(shot = byteArrayOf(1)), ControlsUiState(shot = null))
    }

    @Test fun `many repeated comparisons do not stack overflow`() {
        val a = ControlsUiState(text = "hello", shot = byteArrayOf(5, 6))
        val b = ControlsUiState(text = "hello", shot = byteArrayOf(5, 6))
        repeat(10_000) { assertEquals(a, b) }
    }
}
