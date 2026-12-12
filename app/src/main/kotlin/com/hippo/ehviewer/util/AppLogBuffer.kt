package com.hippo.ehviewer.util

import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import logcat.LogPriority
import logcat.LogcatLogger

/**
 * Fork: bounded in-memory ring buffer capturing app [logcat] entries (`DEBUG` and above) so "Dump logcat" always
 * includes OneDrive sync, memory, and error logs even on Android builds where `logcat -d` returns empty output.
 */
class LogRingBuffer(
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxTotalChars: Int = MAX_TOTAL_CHARS,
    private val maxEntryChars: Int = MAX_ENTRY_CHARS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Entry(
        val timestampMs: Long,
        val priority: LogPriority,
        val tag: String,
        val message: String,
    ) {
        val charCost: Int get() = tag.length + message.length
    }

    private val lock = Any()
    private val entries = ArrayDeque<Entry>()
    private var totalChars = 0

    fun append(priority: LogPriority, tag: String, message: String) {
        val trimmed = if (message.length > maxEntryChars) {
            message.substring(0, maxEntryChars) + "...(truncated)"
        } else {
            message
        }
        val entry = Entry(clock(), priority, tag, trimmed)
        synchronized(lock) {
            entries.addLast(entry)
            totalChars += entry.charCost
            while (entries.size > maxEntries || (totalChars > maxTotalChars && entries.size > 1)) {
                totalChars -= entries.removeFirst().charCost
            }
        }
    }

    fun snapshot(): List<Entry> = synchronized(lock) { entries.toList() }

    fun write(writer: Writer) {
        val list = snapshot()
        writer.write("======== App Log (${list.size} entries) ========\n")
        if (list.isEmpty()) {
            writer.write("(empty)\n\n")
            writer.flush()
            return
        }
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
        list.forEach { entry ->
            val time = format.format(Date(entry.timestampMs))
            val level = priorityLetter(entry.priority)
            val lines = entry.message.split('\n')
            lines.forEachIndexed { idx, line ->
                if (idx == 0) {
                    writer.write("$time $level/${entry.tag}: $line\n")
                } else {
                    writer.write("$time $level/${entry.tag}:     $line\n")
                }
            }
        }
        writer.write("\n")
        writer.flush()
    }

    private fun priorityLetter(priority: LogPriority): Char = when (priority) {
        LogPriority.VERBOSE -> 'V'
        LogPriority.DEBUG -> 'D'
        LogPriority.INFO -> 'I'
        LogPriority.WARN -> 'W'
        LogPriority.ERROR -> 'E'
        LogPriority.ASSERT -> 'A'
    }

    companion object {
        const val MAX_ENTRIES = 1_500
        const val MAX_TOTAL_CHARS = 512 * 1024
        const val MAX_ENTRY_CHARS = 8 * 1024
    }
}

/** Process-wide [LogcatLogger] backed by [LogRingBuffer]. */
object AppLogBuffer : LogcatLogger {
    private val buffer = LogRingBuffer()

    override fun isLoggable(priority: LogPriority, tag: String): Boolean = priority.priorityInt >= LogPriority.DEBUG.priorityInt

    override fun log(priority: LogPriority, tag: String, message: String) {
        buffer.append(priority, tag, message)
    }

    fun write(writer: Writer) = buffer.write(writer)
}
