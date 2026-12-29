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

    @Test fun `aggregate archive quota accepts bounded MiB values`() {
        assertEquals(64, ArchiveRetentionInput.parseTotalMiB("64"))
        assertEquals(512, ArchiveRetentionInput.parseTotalMiB(" 512 "))
        assertEquals(4096, ArchiveRetentionInput.parseTotalMiB("4096"))
        assertEquals(64L * 1024 * 1024, ArchiveRetentionInput.totalBytes(64))
        for (bad in listOf("", "63", "4097", "-1", "1.5", "10000", "  ")) {
            assertNull("'$bad'", ArchiveRetentionInput.parseTotalMiB(bad))
        }
    }

    @Test fun `the age limit accepts whole days up to ten years and zero means none`() {
        assertEquals(0, ArchiveRetentionInput.parseDays("0"))
        assertEquals(30, ArchiveRetentionInput.parseDays(" 30 "))
        assertEquals(3650, ArchiveRetentionInput.parseDays("3650"))
        for (bad in listOf("", "3651", "-1", "1.5", "ten", "12345", " ")) assertNull("'$bad'", ArchiveRetentionInput.parseDays(bad))
        assertNull(ArchiveRetentionInput.ageMillis(0))
        assertEquals(86_400_000L, ArchiveRetentionInput.ageMillis(1))
        assertEquals(3650L * 86_400_000L, ArchiveRetentionInput.ageMillis(3650))
    }
}
