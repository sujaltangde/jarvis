package com.jarvis.assistant.util

import android.os.Debug
import java.io.File

/** Cheap memory numbers for the debug panel. */
object MemoryStats {
    private const val MB = 1024L * 1024L

    /** Resident set size of this process in MB (includes mmap'd model pages). */
    fun rssMb(): Long = try {
        File("/proc/self/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("VmRSS:") }
                ?.filter { it.isDigit() }?.toLongOrNull()?.div(1024) ?: -1
        }
    } catch (e: Exception) {
        -1
    }

    fun nativeHeapMb(): Long = Debug.getNativeHeapAllocatedSize() / MB

    fun javaHeapMb(): Long {
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / MB
    }

    fun summary(): String = "RSS ${rssMb()} MB · native ${nativeHeapMb()} MB · java ${javaHeapMb()} MB"
}
