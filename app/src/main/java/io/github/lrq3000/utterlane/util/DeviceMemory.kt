package io.github.lrq3000.utterlane.util

import android.app.ActivityManager
import android.content.Context

/**
 * Process-wide total-RAM reading.
 *
 * The value never changes for a running process, and every consumer (speaker
 * quant recommendation, onboarding storage estimate) must agree with the others.
 * Reading it once here is therefore both cheaper and more consistent than
 * re-querying ActivityManager at each call site; callers must not cache a second
 * copy of their own.
 */
object DeviceMemory {
    @Volatile private var cached = -1L

    fun totalBytes(context: Context): Long {
        val current = cached
        if (current >= 0) return current
        return synchronized(this) {
            if (cached < 0) {
                val info = ActivityManager.MemoryInfo()
                context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
                cached = info.totalMem.coerceAtLeast(0)
            }
            cached
        }
    }

    /** Test seam: lets a unit test pin a device capacity without an ActivityManager. */
    internal fun overrideForTest(bytes: Long) {
        synchronized(this) { cached = bytes }
    }

    internal fun resetForTest() {
        synchronized(this) { cached = -1 }
    }
}
