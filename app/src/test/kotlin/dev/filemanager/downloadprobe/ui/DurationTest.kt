package dev.filemanager.downloadprobe.ui

import org.junit.Assert.*
import org.junit.Test

class DurationTest {
    @Test fun sharedDeadlineUsesChosenUnit() {
        assertEquals(300_000L, durationMillis("5", 0))
        assertEquals(21_600_000L, durationMillis("6", 1))
        assertEquals(172_800_000L, durationMillis("2", 2))
    }

    @Test fun invalidDurationsCannotBecomePermanentOrOverflow() {
        for (value in listOf("", "-1", "0", "1.5", Long.MAX_VALUE.toString())) {
            assertNull(durationMillis(value, 2))
        }
        assertNull(durationMillis("1", 3))
    }
}
