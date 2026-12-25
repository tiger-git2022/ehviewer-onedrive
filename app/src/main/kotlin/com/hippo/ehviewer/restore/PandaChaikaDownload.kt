package com.hippo.ehviewer.restore

import android.os.ParcelFileDescriptor
import arrow.fx.coroutines.parMap
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.list
import com.ehviewer.core.files.mkdirs
import com.ehviewer.core.files.moveTo
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.files.read
import com.ehviewer.core.files.write
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.EhApplication.Companion.ktorClient
import com.hippo.ehviewer.chapters.PandaPages
import com.hippo.ehviewer.download.PageRange
import com.hippo.ehviewer.download.PageRanges
import com.hippo.ehviewer.download.PartialDownloads
import com.hippo.ehviewer.download.downloadDir
import com.hippo.ehviewer.spider.timeoutBySpeed
import com.hippo.ehviewer.util.copyTo
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.io.asInputStream
import kotlinx.io.asOutputStream
import okio.Path

/**
 * Fork: the download of a gallery restored from PandaChika, saved as "<gid>.zip" in the download folder.
 * - Full download streams the archive in a single HTTP GET.
 * - Partial download (see [PartialDownloads]) reads only the 64 KiB ZIP central directory and downloads just the
 *   picked pages via HTTP Range into "<gid>.panda" (kept when stopped so it resumes), then packs only them into
 *   "<gid>.zip". If remote Range indexing or Range GET is unavailable (e.g. ZIP64 or non-Range mirror), it falls
 *   back to downloading the archive and filtering it locally to the picked pages before saving "<gid>.zip".
 * The download list then counts it as downloaded and the reader reads the archive (DownloadManager.archiveFile).
 */
object PandaChaikaDownload {
    private const val TAG = "PandaChaikaDownload"
    private const val PARTIAL_CONCURRENCY = 4
    private val IMAGE_EXTENSIONS = setOf("jpeg", "jpg", "png", "gif", "webp", "bmp", "ico", "wbmp", "heic", "heif", "avif")

    data class Result(val galleryPages: Int, val downloadedPages: Int, val partial: Boolean)

    internal data class FilterResult(val totalPages: Int, val writtenPages: Int, val filtered: Boolean)

    /**
     * Downloads [info], respecting [PartialDownloads] when pages were picked for [info.gid].
     * Tells [onPages] the gallery/download page counts once known, [onPage] each page saved in partial Range mode
     * (page index or -1 for initial resume count, done in all), [onPageProgress] bytes of a Range page, and
     * [onArchiveProgress] bytes of a full-archive GET.
     */
    suspend fun download(
        info: DownloadInfo,
        onPages: suspend (galleryPages: Int, downloadPages: Int, partial: Boolean) -> Unit,
        onPage: suspend (index: Int, done: Int) -> Unit,
        onPageProgress: suspend (index: Int, total: Long, done: Long, read: Int) -> Unit,
        onArchiveProgress: suspend (total: Long, done: Long, read: Int) -> Unit,
    ): Result {
        val gallery = RestoredGalleries[info.gid]?.takeIf { it.archiveUrl != null } ?: PandaChaikaApi.gallery(info.gid)
        val url = checkNotNull(gallery?.archiveUrl) { "PandaChika has no archive of ${info.gid}" }
        val dir = checkNotNull(info.downloadDir) { "No download folder" }
        dir.mkdirs()

        val ranges = PartialDownloads.text(info.gid)?.let(PageRanges::parse)?.takeIf { it.isNotEmpty() }
        if (ranges != null) {
            val zip = try {
                PandaPages.index(url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(TAG, e)
                null
            }
            if (zip != null) {
                val galleryPages = zip.pages.size
                val indices = selectIndices(ranges, galleryPages)
                if (indices == null) {
                    onPages(galleryPages, galleryPages, false)
                    downloadFullArchive(url, dir, info.gid, onArchiveProgress)
                    return Result(galleryPages, galleryPages, partial = false)
                }
                try {
                    onPages(galleryPages, indices.size, true)
                    downloadPartialByRange(url, zip, indices, dir, info.gid, onPage, onPageProgress)
                    return Result(galleryPages, indices.size, partial = true)
                } catch (e: PandaPages.RangeNotSupportedException) {
                    logcat(TAG, e)
                }
            }
            val fallback = downloadAndFilterArchive(url, ranges, dir, info.gid, info.pages, onPages, onArchiveProgress)
            return Result(fallback.totalPages, fallback.writtenPages, partial = fallback.filtered)
        }

        val galleryPages = info.pages.takeIf { it > 0 } ?: gallery.filecount.coerceAtLeast(1)
        onPages(galleryPages, galleryPages, false)
        downloadFullArchive(url, dir, info.gid, onArchiveProgress)
        return Result(galleryPages, galleryPages, partial = false)
    }

    /** Pages (0-based) to download for [ranges] in a gallery of [pages] pages; null when all pages are selected. */
    internal fun selectIndices(ranges: List<PageRange>, pages: Int): List<Int>? {
        if (pages <= 0) return null
        return PageRanges.indices(ranges, pages).takeIf { it.isNotEmpty() && it.size < pages }
    }

    /** Canonical entry name preserving the original 1-based gallery page number and a lowercase image extension. */
    internal fun entryFilename(index: Int, entryName: String): String {
        val ext = entryName.substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.US)
            .takeIf { it in IMAGE_EXTENSIONS } ?: "jpg"
        return "%08d.%s".format(Locale.US, index + 1, ext)
    }

    private suspend fun downloadFullArchive(
        url: String,
        dir: Path,
        gid: Long,
        onProgress: suspend (total: Long, done: Long, read: Int) -> Unit,
    ) {
        val temp = dir / "$gid.zip.part"
        val target = dir / "$gid.zip"
        try {
            timeoutBySpeed(
                url,
                { builder -> ktorClient.prepareGet(url) { builder() } },
                onProgress,
                { response -> response.bodyAsChannel().copyTo(temp) },
            )
            if (target.exists()) target.delete()
            temp moveTo target
        } finally {
            if (temp.exists()) temp.delete()
        }
        cleanupStaging(dir / "$gid.panda")
    }

    private suspend fun downloadPartialByRange(
        url: String,
        zip: PandaPages.ZipIndex,
        indices: List<Int>,
        dir: Path,
        gid: Long,
        onPage: suspend (index: Int, done: Int) -> Unit,
        onPageProgress: suspend (index: Int, total: Long, done: Long, read: Int) -> Unit,
    ) {
        val staging = dir / "$gid.panda"
        staging.mkdirs()
        val items = indices.map { pageIndex ->
            val entry = zip.pages[pageIndex]
            Triple(pageIndex, entry, entryFilename(pageIndex, entry.name))
        }
        val done = AtomicInteger(items.count { (_, _, name) -> (staging / name).exists() })
        val alreadyDone = done.get()
        if (alreadyDone > 0) {
            onPage(-1, alreadyDone)
        }
        items.filterNot { (_, _, name) -> (staging / name).exists() }
            .parMap(concurrency = PARTIAL_CONCURRENCY) { (pageIndex, entry, name) ->
                val bytes = PandaPages.readWithProgress(url, entry, zip.size) { total, received, read ->
                    onPageProgress(pageIndex, total, received, read)
                } ?: throw IOException("Failed to extract page ${pageIndex + 1} (${entry.name}) from PandaChika archive")
                val target = staging / name
                val part = staging / "$name.part"
                try {
                    part.write { write(bytes) }
                    if (target.exists()) target.delete()
                    part moveTo target
                } finally {
                    if (part.exists()) part.delete()
                }
                onPage(pageIndex, done.incrementAndGet())
            }
        val temp = dir / "$gid.zip.part"
        val target = dir / "$gid.zip"
        try {
            temp.write {
                ZipOutputStream(asOutputStream()).use { zos ->
                    // Images do not shrink: store uncompressed deflate blocks, only framed
                    zos.setLevel(Deflater.NO_COMPRESSION)
                    items.forEach { (_, _, name) ->
                        zos.putNextEntry(ZipEntry(name))
                        (staging / name).read { asInputStream().copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
            if (target.exists()) target.delete()
            temp moveTo target
        } finally {
            if (temp.exists()) temp.delete()
        }
        cleanupStaging(staging)
    }

    private suspend fun downloadAndFilterArchive(
        url: String,
        ranges: List<PageRange>,
        dir: Path,
        gid: Long,
        knownPages: Int,
        onPages: suspend (galleryPages: Int, downloadPages: Int, partial: Boolean) -> Unit,
        onArchiveProgress: suspend (total: Long, done: Long, read: Int) -> Unit,
    ): FilterResult {
        val temp = dir / "$gid.zip.part"
        val filtered = dir / "$gid.zip.filtered"
        val target = dir / "$gid.zip"
        val fallbackPages = knownPages.coerceAtLeast(1)
        onPages(fallbackPages, fallbackPages, false)
        try {
            timeoutBySpeed(
                url,
                { builder -> ktorClient.prepareGet(url) { builder() } },
                onArchiveProgress,
                { response -> response.bodyAsChannel().copyTo(temp) },
            )
            var result: FilterResult? = null
            filtered.write {
                result = filterZipStream(
                    openInput = { ParcelFileDescriptor.AutoCloseInputStream(temp.openFileDescriptor("r")) },
                    output = asOutputStream(),
                    ranges = ranges,
                )
            }
            val filterResult = result
            if (filterResult != null && filterResult.filtered && filterResult.writtenPages > 0) {
                onPages(filterResult.totalPages, filterResult.writtenPages, true)
                if (target.exists()) target.delete()
                filtered moveTo target
                cleanupStaging(dir / "$gid.panda")
                return filterResult
            }
            val totalPages = filterResult?.totalPages ?: fallbackPages
            onPages(totalPages, totalPages, false)
            if (target.exists()) target.delete()
            temp moveTo target
            cleanupStaging(dir / "$gid.panda")
            return FilterResult(totalPages, totalPages, filtered = false)
        } finally {
            if (filtered.exists()) filtered.delete()
            if (temp.exists()) temp.delete()
        }
    }

    /**
     * Filters a ZIP stream to only the image entries matching [ranges], preserving gallery page numbers as entry
     * names. Uses two streaming passes via [openInput] so large archives never need to be loaded into memory.
     * Returns null when the archive contains no image entries; returns [FilterResult.filtered] = false without
     * writing to [output] when all pages are selected.
     */
    internal fun filterZipStream(
        openInput: () -> InputStream,
        output: OutputStream,
        ranges: List<PageRange>,
    ): FilterResult? {
        val names = ArrayList<String>()
        openInput().use { input ->
            ZipInputStream(input).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory && PandaPages.isImageName(entry.name)) {
                        names += entry.name
                    }
                    zis.closeEntry()
                }
            }
        }
        if (names.isEmpty()) return null
        val sorted = names.distinct().sortedBy(PandaPages::sortKey)
        val indices = selectIndices(ranges, sorted.size)
            ?: return FilterResult(totalPages = sorted.size, writtenPages = sorted.size, filtered = false)
        val selected = indices.associate { pageIndex ->
            val originalName = sorted[pageIndex]
            originalName to entryFilename(pageIndex, originalName)
        }
        val writtenNames = HashSet<String>(selected.size)
        ZipOutputStream(output).use { zos ->
            zos.setLevel(Deflater.NO_COMPRESSION)
            openInput().use { input ->
                ZipInputStream(input).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val mapped = if (!entry.isDirectory) selected[entry.name] else null
                        if (mapped != null && writtenNames.add(entry.name)) {
                            zos.putNextEntry(ZipEntry(mapped))
                            zis.copyTo(zos)
                            zos.closeEntry()
                        }
                        zis.closeEntry()
                    }
                }
            }
        }
        return FilterResult(totalPages = sorted.size, writtenPages = writtenNames.size, filtered = true)
    }

    private fun cleanupStaging(staging: Path) {
        if (!staging.exists()) return
        staging.list().forEach { it.delete() }
        staging.delete()
    }
}
