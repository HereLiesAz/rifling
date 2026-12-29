package com.azzahid.jezail.core.services

import com.topjohnwu.superuser.Shell

/** Reads libsu's cached root shell when present, otherwise checks the app's grant state without prompting. */
internal object RootAvailabilityProbe {
    fun isAvailable(): Boolean? = runCatching {
        Shell.getCachedShell()?.isRoot ?: Shell.isAppGrantedRoot()
    }.getOrNull()
}
