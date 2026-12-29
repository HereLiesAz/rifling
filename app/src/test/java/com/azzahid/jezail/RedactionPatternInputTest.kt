package com.azzahid.jezail

import com.azzahid.jezail.core.data.RedactionPatternInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RedactionPatternInputTest {
    @Test fun acceptsEmptyAndValidNewlineSeparatedPatterns() {
        assertEquals(emptyList<String>(), RedactionPatternInput.parse(""))
        assertEquals(listOf("token=[^ ]+", "user@[a-z.]+"), RedactionPatternInput.parse(" token=[^ ]+ \n\n user@[a-z.]+ "))
    }

    @Test fun rejectsInvalidRegexAndOverlongPatterns() {
        assertNull(RedactionPatternInput.parse("["))
        assertNull(RedactionPatternInput.parse("x".repeat(RedactionPatternInput.MAX_PATTERN_LENGTH + 1)))
    }

    @Test fun rejectsTooManyPatternsAndOversizedInput() {
        assertNull(RedactionPatternInput.parse((1..(RedactionPatternInput.MAX_PATTERNS + 1)).joinToString("\n") { "pattern$it" }))
        assertNull(RedactionPatternInput.parse("x".repeat(RedactionPatternInput.MAX_TOTAL_CHARS + 1)))
    }
}
