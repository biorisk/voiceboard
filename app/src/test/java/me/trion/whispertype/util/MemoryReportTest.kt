package me.trion.whispertype.util

import org.junit.Assert.assertEquals
import org.junit.Test

class MemoryReportTest {
    @Test
    fun `reads kilobyte fields`() {
        val status = "Name:\tx\nVmRSS:\t  123456 kB\nVmSwap:\t       0 kB\n"
        assertEquals(123456L, MemoryReport.field(status, "VmRSS"))
        assertEquals(0L, MemoryReport.field(status, "VmHWM"))
    }
}
