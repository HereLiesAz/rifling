package com.azzahid.jezail.core.assistant

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager

/**
 * Whether the device is in a state where running a local model is a bad idea: severely throttled for heat or short of
 * memory. Local inference loads a multi-gigabyte model and runs flat out for minutes; on a hot or starved device that
 * is refused with a reason instead of risking the foreground app or the recording service.
 */
internal object InferenceGuard {
    /** `PowerManager.THERMAL_STATUS_SEVERE`: the device is throttling hard; this and anything hotter is refused. */
    const val SEVERE = 3

    /** A reason to refuse, or null when it is fine to run. [thermalStatus] is null where the platform cannot say. */
    fun refusal(thermalStatus: Int?, lowMemory: Boolean): String? = when {
        thermalStatus != null && thermalStatus >= SEVERE -> "The device is too hot to run a local model now. Let it cool down and try again."
        lowMemory -> "The device is low on memory. Close other apps and try again."
        else -> null
    }

    /** Read the live state; the thermal status exists from API 29. */
    fun refusal(context: Context): String? {
        val thermal = if (Build.VERSION.SDK_INT >= 29) {
            runCatching { (context.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus }.getOrNull()
        } else null
        val low = runCatching {
            val info = ActivityManager.MemoryInfo()
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
            info.lowMemory
        }.getOrDefault(false)
        return refusal(thermal, low)
    }
}
