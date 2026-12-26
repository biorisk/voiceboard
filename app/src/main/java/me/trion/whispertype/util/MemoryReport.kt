package me.trion.whispertype.util

import java.io.File

/**
 * What this process and the phone say about memory and swap, from the /proc
 * files an app may read. Android hides some of them from apps; those are
 * reported as hidden rather than guessed.
 */
object MemoryReport {
    private var decodes = 0
    private var mostSwappedKb = 0L
    private var majorFaults = 0L

    /** Runs one transcription and notes how swapped out the app was around it. */
    @Synchronized
    fun <T> measure(decode: () -> T): T {
        val swappedBefore = own("VmSwap")
        val faultsBefore = faults()
        try {
            return decode()
        } finally {
            decodes++
            majorFaults += (faults() - faultsBefore).coerceAtLeast(0)
            mostSwappedKb = maxOf(mostSwappedKb, swappedBefore, own("VmSwap"))
        }
    }

    /** Value in kB of a "Name:   123 kB" line; 0 when there is none. */
    internal fun field(text: String, name: String): Long =
        text.lineSequence().firstOrNull { it.startsWith("$name:") }
            ?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull() ?: 0L

    private fun read(path: String): String? = runCatching { File(path).readText() }.getOrNull()

    private fun own(name: String) = field(read("/proc/self/status").orEmpty(), name)

    /** Times this process had to wait for a page to be brought back. */
    private fun faults(): Long =
        read("/proc/self/stat")?.substringAfterLast(')')?.trim()?.split(' ')?.getOrNull(9)?.toLongOrNull() ?: 0L

    private fun mb(kb: Long) = "${kb / 1024} MB"

    @Synchronized
    fun text(): String {
        val phone = read("/proc/meminfo").orEmpty()
        val swapTotal = field(phone, "SwapTotal")
        val areas = read("/proc/swaps")?.lineSequence()?.drop(1)?.filter { it.isNotBlank() }
            ?.map { line -> line.split(Regex("\\s+")).let { "${it[0]} (${mb(it.getOrNull(2)?.toLongOrNull() ?: 0)})" } }
            ?.joinToString()
        val written = read("/proc/vmstat")?.lineSequence()?.firstOrNull { it.startsWith("pswpout ") }
        return listOf(
            "Voiceboard",
            "  In RAM now: ${mb(own("VmRSS"))} (most so far: ${mb(own("VmHWM"))})",
            "  Swapped out now: ${mb(own("VmSwap"))}",
            "  Most swapped around a transcription: ${mb(mostSwappedKb)} ($decodes transcriptions)",
            "  Waits for swapped or unloaded pages while transcribing: $majorFaults",
            "Phone",
            "  RAM: ${mb(field(phone, "MemTotal"))}, available ${mb(field(phone, "MemAvailable"))}",
            "  Swap: ${mb(swapTotal)}, used ${mb(swapTotal - field(phone, "SwapFree"))}",
            "  Where swap lives: ${areas ?: "Android hides this from apps"}",
            "  Pages swapped out since restart: ${written?.substringAfter(' ') ?: "Android hides this from apps"}",
        ).joinToString("\n")
    }
}
