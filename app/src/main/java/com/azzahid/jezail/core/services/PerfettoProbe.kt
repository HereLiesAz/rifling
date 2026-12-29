package com.azzahid.jezail.core.services

import java.io.File

/** Checks the platform Perfetto executable without starting a trace or invoking a privileged command. */
internal object PerfettoProbe {
    const val DEFAULT_PATH = "/system/bin/perfetto"

    fun isExecutable(file: File = File(DEFAULT_PATH)): Boolean =
        file.isFile && file.canExecute()
}
