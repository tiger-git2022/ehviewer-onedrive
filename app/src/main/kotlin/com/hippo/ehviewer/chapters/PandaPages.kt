package com.hippo.ehviewer.chapters

import com.hippo.ehviewer.EhApplication.Companion.ktorClient
import com.hippo.ehviewer.client.executeSafely
import com.hippo.ehviewer.spider.timeoutBySpeed
import com.hippo.ehviewer.util.ensureSuccess
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.Inflater

/**
 * Fork: a few pages of an archive of panda.chaika.moe, to compare a favorite gone from E-H with its raw there. The site
 * has no thumbnails, only the zip of the full pages (several MB each): its index is read from the end of the zip, then
 * only the pages taken, each by a range of bytes.
 */
object PandaPages {
    /** A file of a zip: [offset] that of its local header. */
    data class Entry(val name: String, val method: Int, val compressedSize: Long, val offset: Long)

    /** Fork: parsed ZIP archive index: total archive [size] in bytes and ordered image [pages]. */
    data class ZipIndex(val size: Long, val pages: List<Entry>)

    /** Fork: thrown when a remote server ignores HTTP Range requests for a partial page download. */
    class RangeNotSupportedException(message: String) : IOException(message)

    private const val TAIL = 65_536L
    private const val MAX_UNRANGED_BYTES = 4L * 1024 * 1024
    private const val LOCAL_HEADER = 30
    private const val MAX_LOCAL_EXTRA = 1024
    private val IMAGE = Regex("""\.(jpe?g|png|webp|gif|bmp|heic|heif|avif)$""", RegexOption.IGNORE_CASE)
    private val DIGITS = Regex("""\d+""")

    /**
     * Where the central directory of a zip is, (offset, size), from its last bytes [tail]; null when not found or a
     * zip64 one.
     */
    fun centralDirectory(tail: ByteArray): Pair<Long, Int>? {
        for (i in tail.size - 22 downTo 0) {
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4b.toByte() && tail[i + 2] == 5.toByte() && tail[i + 3] == 6.toByte()) {
                val buffer = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
                val size = buffer.getInt(i + 12).toLong() and 0xffffffffL
                val offset = buffer.getInt(i + 16).toLong() and 0xffffffffL
                if (size == 0xffffffffL || offset == 0xffffffffL) return null
                return offset to size.toInt()
            }
        }
        return null
    }

    /** The files of the central directory [cd]. */
    fun entries(cd: ByteArray): List<Entry> {
        val buffer = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN)
        val entries = ArrayList<Entry>()
        var p = 0
        while (p + 46 <= cd.size && buffer.getInt(p) == 0x02014b50) {
            val method = buffer.getShort(p + 10).toInt() and 0xffff
            val compressed = buffer.getInt(p + 20).toLong() and 0xffffffffL
            val nameLength = buffer.getShort(p + 28).toInt() and 0xffff
            val extraLength = buffer.getShort(p + 30).toInt() and 0xffff
            val commentLength = buffer.getShort(p + 32).toInt() and 0xffff
            val offset = buffer.getInt(p + 42).toLong() and 0xffffffffL
            if (p + 46 + nameLength > cd.size) break
            val name = String(cd, p + 46, nameLength, Charsets.UTF_8)
            entries += Entry(name, method, compressed, offset)
            p += 46 + nameLength + extraLength + commentLength
        }
        return entries
    }

    /** Whether [name] is a playable image entry inside a gallery archive. */
    fun isImageName(name: String): Boolean = !name.endsWith('/') && IMAGE.containsMatchIn(name) && !name.startsWith("__MACOSX")

    /** Natural sort key matching page order (numeric runs compared by value). */
    fun sortKey(name: String): String = name.lowercase().replace(DIGITS) { it.value.trimStart('0').padStart(12, '0') }

    /** The images of [entries] in the order of the pages: by name, the numbers in it by their value. */
    fun pages(entries: List<Entry>): List<Entry> = entries.filter { isImageName(it.name) }
        .sortedBy { sortKey(it.name) }

    /** [count] pages of [total] (from 0), spread from the start to the end, the very first and last left out. */
    fun spread(total: Int, count: Int): List<Int> {
        if (total <= count) return (0 until total).toList()
        return (0 until count).map { i -> (((i + 0.5) / count) * total).toInt().coerceIn(0, total - 1) }.distinct()
    }

    /** The bytes of [url] in [spec] ("first-last", or "-n" for the last n), and the size of the whole file. */
    private suspend fun range(url: String, spec: String): Pair<ByteArray, Long?> = ktorClient.prepareGet(url) {
        header(HttpHeaders.Range, "bytes=$spec")
    }.executeSafely {
        it.status.ensureSuccess()
        // Guard against servers ignoring Range and sending a huge 200 OK body into memory
        if (it.status == HttpStatusCode.OK && (it.contentLength() ?: Long.MAX_VALUE) > MAX_UNRANGED_BYTES) {
            return@executeSafely ByteArray(0) to null
        }
        val bytes = it.readRawBytes()
        val total = it.headers[HttpHeaders.ContentRange]?.substringAfterLast('/')?.toLongOrNull()
            ?: if (it.status == HttpStatusCode.OK) bytes.size.toLong() else null
        bytes to total
    }

    /** Fork: Range GET with speed/connect timeouts; rejects non-206 responses before buffering the body. */
    private suspend fun rangeWithSpeed(
        url: String,
        spec: String,
        onProgress: suspend (total: Long, done: Long, read: Int) -> Unit,
    ): ByteArray = timeoutBySpeed(
        url,
        { builder ->
            ktorClient.prepareGet(url) {
                builder()
                header(HttpHeaders.Range, "bytes=$spec")
            }
        },
        onProgress,
        { response ->
            if (response.status != HttpStatusCode.PartialContent) {
                throw RangeNotSupportedException("Server did not honor Range bytes=$spec (HTTP ${response.status.value})")
            }
            response.readRawBytes()
        },
    )

    /**
     * Fork: reads only the central directory of the remote ZIP at [url] (via a 64 KiB suffix Range request) and
     * returns its total byte size and sorted image entries; null when unreadable or containing no images.
     */
    suspend fun index(url: String): ZipIndex? {
        val (tail, size) = range(url, "-$TAIL")
        size ?: return null
        val (cdOffset, cdSize) = centralDirectory(tail) ?: return null
        if (cdOffset < 0 || cdSize <= 0 || cdOffset + cdSize > size) return null
        val tailStart = size - tail.size
        val cd = if (cdOffset >= tailStart) {
            val start = (cdOffset - tailStart).toInt()
            if (start + cdSize > tail.size) return null
            tail.copyOfRange(start, start + cdSize)
        } else {
            range(url, "$cdOffset-${cdOffset + cdSize - 1}").first
        }
        val pages = pages(entries(cd))
        return if (pages.isEmpty()) null else ZipIndex(size, pages)
    }

    /** Fork: reads the image entries of a local ZIP/CBZ archive via [FileChannel] without unpacking it. */
    fun indexLocal(channel: FileChannel): ZipIndex? {
        val size = channel.size()
        if (size < 22L) return null
        val tailSize = minOf(size, TAIL).toInt()
        val tail = readChannelBytes(channel, size - tailSize, tailSize)
        val (cdOffset, cdSize) = centralDirectory(tail) ?: return null
        if (cdOffset < 0 || cdSize <= 0 || cdOffset + cdSize > size) return null
        val cd = readChannelBytes(channel, cdOffset, cdSize)
        val pages = pages(entries(cd))
        return if (pages.isEmpty()) null else ZipIndex(size, pages)
    }

    /**
     * The pages of the zip at [url]: how many, and the bytes of those of [pick] (given that count, it answers the
     * indices to take), [onPage] told after each. Null when it is not a zip read this way.
     */
    suspend fun sample(url: String, pick: (Int) -> List<Int>, onPage: (Int) -> Unit): Pair<Int, List<Pair<Int, ByteArray>>>? {
        val zip = index(url) ?: return null
        val pages = zip.pages
        val taken = pick(pages.size).mapIndexedNotNull { done, index ->
            val bytes = runCatching { read(url, pages[index], zip.size) }.getOrNull()
            onPage(done + 1)
            bytes?.let { index to it }
        }
        return pages.size to taken
    }

    /** The bytes of the file [entry] of the zip at [url], uncompressed. */
    suspend fun read(url: String, entry: Entry, fileSize: Long? = null): ByteArray? =
        readEntry(entry, fileSize) { spec -> range(url, spec).first }

    /**
     * Fork: reads and decompresses [entry] of the zip at [url] via HTTP Range with speed/connect timeouts
     * ([timeoutBySpeed]) and transfer progress [onProgress]. Throws [RangeNotSupportedException] if the server
     * ignores HTTP Range.
     */
    suspend fun readWithProgress(
        url: String,
        entry: Entry,
        fileSize: Long? = null,
        onProgress: suspend (total: Long, done: Long, read: Int) -> Unit,
    ): ByteArray? = readEntry(entry, fileSize) { spec -> rangeWithSpeed(url, spec, onProgress) }

    private suspend inline fun readEntry(
        entry: Entry,
        fileSize: Long?,
        fetchRange: suspend (spec: String) -> ByteArray,
    ): ByteArray? {
        val rawEnd = entry.offset + LOCAL_HEADER + entry.name.toByteArray().size + MAX_LOCAL_EXTRA + entry.compressedSize - 1
        val end = if (fileSize != null && fileSize > 0) rawEnd.coerceAtMost(fileSize - 1) else rawEnd
        if (end < entry.offset) return null
        val bytes = fetchRange("${entry.offset}-$end")
        val header = parseLocalHeader(bytes) ?: return null
        val compressedSize = entry.compressedSize.toInt()
        if (compressedSize < 0) return null
        val stop = header.dataStart + compressedSize
        val payload = if (stop <= bytes.size) {
            bytes.copyOfRange(header.dataStart, stop)
        } else {
            // Local extra field exceeded MAX_LOCAL_EXTRA: fetch the exact compressed payload range once
            val payloadStart = entry.offset + header.dataStart
            val payloadEnd = payloadStart + entry.compressedSize - 1
            val exact = fetchRange("$payloadStart-$payloadEnd")
            if (exact.size < compressedSize) return null
            exact.copyOfRange(0, compressedSize)
        }
        return decompress(entry.method, payload)
    }

    /** Fork: reads and decompresses [entry] from a local ZIP/CBZ [channel]. */
    fun readLocal(channel: FileChannel, entry: Entry): ByteArray? {
        val headerBytes = readChannelBytes(channel, entry.offset, LOCAL_HEADER)
        val header = parseLocalHeader(headerBytes) ?: return null
        val compressedSize = entry.compressedSize.toInt()
        if (compressedSize <= 0) return null
        val payload = readChannelBytes(channel, entry.offset + header.dataStart, compressedSize)
        if (payload.size < compressedSize) return null
        return decompress(entry.method, payload)
    }

    private data class LocalHeader(val dataStart: Int)

    private fun parseLocalHeader(bytes: ByteArray): LocalHeader? {
        if (bytes.size < LOCAL_HEADER) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.getInt(0) != 0x04034b50) return null
        val nameLen = buffer.getShort(26).toInt() and 0xffff
        val extraLen = buffer.getShort(28).toInt() and 0xffff
        return LocalHeader(LOCAL_HEADER + nameLen + extraLen)
    }

    private fun decompress(method: Int, data: ByteArray): ByteArray? = when (method) {
        0 -> data
        8 -> inflate(data)
        else -> null
    }

    private fun readChannelBytes(channel: FileChannel, position: Long, length: Int): ByteArray {
        val buffer = ByteBuffer.allocate(length)
        var offset = position
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer, offset)
            if (read <= 0) break
            offset += read
        }
        return if (buffer.position() == length) buffer.array() else buffer.array().copyOf(buffer.position())
    }

    private fun inflate(data: ByteArray): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(data)
            val out = java.io.ByteArrayOutputStream(data.size * 2)
            val chunk = ByteArray(64 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(chunk)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                out.write(chunk, 0, n)
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }
}
