package com.azzahid.jezail

import com.azzahid.jezail.core.data.ArchiveRetentionInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** P1.5 b: the retention field accepts only whole numbers inside a fixed bound. */
class ArchiveRetentionInputTest {
    @Test fun `whole numbers in range are accepted with surrounding whitespace ignored`() {
        assertEquals(0, ArchiveRetentionInput.parse("0"))
        assertEquals(20, ArchiveRetentionInput.parse(" 20 "))
        assertEquals(200, ArchiveRetentionInput.parse("200"))
        assertEquals(7, ArchiveRetentionInput.parse("007"))
    }

    @Test fun `anything else is rejected and changes nothing`() {
        for (bad in listOf("", " ", "-1", "201", "1000", "1.5", "1e2", "twenty", "٣", "+5", "0x10", "5 5", "9999999999")) {
            assertNull("'$bad'", ArchiveRetentionInput.parse(bad))
        }
    }
}
