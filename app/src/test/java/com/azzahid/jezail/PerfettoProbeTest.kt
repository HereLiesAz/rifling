package com.azzahid.jezail

import com.azzahid.jezail.core.services.PerfettoProbe
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PerfettoProbeTest {
    @Test fun reportsOnlyExistingExecutableFilesAsAvailable() {
        val dir = Files.createTempDirectory("perfetto-probe").toFile()
        try {
            val binary = File(dir, "perfetto")
            assertFalse(PerfettoProbe.isExecutable(binary))
            binary.writeText("#!/bin/sh\nexit 0\n")
            assertFalse(PerfettoProbe.isExecutable(binary))
            binary.setExecutable(true)
            assertTrue(PerfettoProbe.isExecutable(binary))
        } finally {
            dir.deleteRecursively()
        }
    }
}
