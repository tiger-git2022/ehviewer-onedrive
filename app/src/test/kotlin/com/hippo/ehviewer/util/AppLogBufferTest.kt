package com.hippo.ehviewer.util

import java.io.StringWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import logcat.LogPriority

class AppLogBufferTest {
    @Test
    fun evictsOldestEntriesByCountAndTotalChars() {
        var now = 1_000L
        val buffer = LogRingBuffer(maxEntries = 3, maxTotalChars = 40, maxEntryChars = 20, clock = { now += 1_000L; now })
        buffer.append(LogPriority.DEBUG, "Sync", "first")
        buffer.append(LogPriority.INFO, "Sync", "second")
        buffer.append(LogPriority.WARN, "Sync", "third")
        buffer.append(LogPriority.ERROR, "Sync", "fourth")

        val snap = buffer.snapshot()
        assertEquals(listOf("second", "third", "fourth"), snap.map { it.message })

        // Adding a larger entry evicts earlier entries to stay within maxTotalChars
        buffer.append(LogPriority.ERROR, "Sync", "1234567890123456789012345")
        val after = buffer.snapshot()
        assertEquals(1, after.size)
        assertTrue(after.single().message.endsWith("...(truncated)"))
        assertEquals("12345678901234567890...(truncated)", after.single().message)
    }

    @Test
    fun writesFormattedHeaderAndMultilineMessages() {
        val buffer = LogRingBuffer(clock = { 0L })
        buffer.append(LogPriority.ERROR, "FavoritesIndex", "upload failed\nline two")

        val out = StringWriter()
        buffer.write(out)
        val text = out.toString()
        assertTrue(text.contains("======== App Log (1 entries) ========"))
        assertTrue(text.contains("E/FavoritesIndex: upload failed\n"))
        assertTrue(text.contains("E/FavoritesIndex:     line two\n"))
    }

    @Test
    fun appLogBufferSkipsVerboseAndCapturesDebugAndAbove() {
        assertFalse(AppLogBuffer.isLoggable(LogPriority.VERBOSE, "Test"))
        assertTrue(AppLogBuffer.isLoggable(LogPriority.DEBUG, "Test"))
        assertTrue(AppLogBuffer.isLoggable(LogPriority.INFO, "Test"))
        assertTrue(AppLogBuffer.isLoggable(LogPriority.WARN, "Test"))
        assertTrue(AppLogBuffer.isLoggable(LogPriority.ERROR, "Test"))
    }
}
