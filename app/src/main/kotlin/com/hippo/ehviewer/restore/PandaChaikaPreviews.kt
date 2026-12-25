package com.hippo.ehviewer.restore

import android.os.ParcelFileDescriptor
import androidx.collection.SieveCache
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.model.GalleryPreview
import com.ehviewer.core.model.V1GalleryPreview
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.chapters.PandaPages
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.PartialDownloads
import com.hippo.ehviewer.download.archiveFile
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import moe.tarsin.coroutines.runSuspendCatching
import okio.Path

/**
 * Fork: on-demand preview thumbnails for galleries restored from PandaChika.
 *
 * PandaChika does not serve server-side thumbnails, only full ZIP archives that support HTTP Range requests.
 * Regardless of total archive size, reading the ZIP central directory takes only 64 KiB:
 * - Already-downloaded archives of any size are indexed and read locally with zero network traffic.
 * - Online archives always fetch the 64 KiB central directory and auto-preview every page whose compressed size is
 *   within [MAX_AUTO_PAGE_BYTES] (2 MiB).
 * - Online pages larger than [MAX_AUTO_PAGE_BYTES] are flagged so the UI can warn the user and let them load
 *   either individual oversized pages or all of them on demand.
 */
object PandaChaikaPreviews {
    private const val TAG = "PandaChaikaPreviews"

    const val SCHEME = "ehv-panda-preview://"
    const val TOKEN = "pandachaika"

    /** Automatic online preview cap per single page: 2 MiB. */
    const val MAX_AUTO_PAGE_BYTES = 2L * 1024 * 1024

    /** Max concurrent HTTP Range page fetches so scrolling does not flood panda.chaika.moe. */
    private const val REMOTE_CONCURRENCY = 4

    data class PreviewRef(val gid: Long, val index: Int)

    sealed interface PreviewState {
        data object Loading : PreviewState

        /**
         * [previews] lists every page in the archive. [oversizedPages] maps page index -> compressed byte size for
         * online pages exceeding [MAX_AUTO_PAGE_BYTES] (always empty when [fromLocal] is true or the user opted in).
         */
        data class Ready(
            val previews: List<GalleryPreview>,
            val fromLocal: Boolean,
            val oversizedPages: Map<Int, Long> = emptyMap(),
        ) : PreviewState

        /** Every page in the online archive exceeds [MAX_AUTO_PAGE_BYTES]; previews wait for user opt-in. */
        data class AllPagesTooLarge(val pageCount: Int, val averagePageBytes: Long) : PreviewState

        data object Unavailable : PreviewState
    }

    private sealed interface IndexSource {
        val pages: List<PandaPages.Entry>

        data class Local(val path: Path, override val pages: List<PandaPages.Entry>) : IndexSource
        data class Remote(val url: String, val size: Long, override val pages: List<PandaPages.Entry>) : IndexSource
    }

    private val indexCache = SieveCache<Long, IndexSource>(32)
    private val loadLocks = ConcurrentHashMap<Long, Mutex>()
    private val remoteSemaphore = Semaphore(REMOTE_CONCURRENCY)

    fun previewUrl(gid: Long, index: Int): String = "$SCHEME$gid/$index.jpg"

    fun parsePreviewUrl(url: String): PreviewRef? {
        if (!url.startsWith(SCHEME)) return null
        val rest = url.removePrefix(SCHEME).removeSuffix(".jpg")
        val slash = rest.indexOf('/')
        if (slash <= 0 || slash >= rest.lastIndex) return null
        val gid = rest.substring(0, slash).toLongOrNull() ?: return null
        val index = rest.substring(slash + 1).toIntOrNull()?.takeIf { it >= 0 } ?: return null
        return PreviewRef(gid, index)
    }

    fun previewListOf(gid: Long, count: Int): List<GalleryPreview> = List(count) { index ->
        V1GalleryPreview(url = previewUrl(gid, index), position = index, pToken = TOKEN)
    }

    /** Returns online pages exceeding [MAX_AUTO_PAGE_BYTES], or empty when reading locally or [allowLarge] is set. */
    internal fun oversizedPagesOf(
        entries: List<PandaPages.Entry>,
        fromLocal: Boolean,
        allowLarge: Boolean,
    ): Map<Int, Long> {
        if (fromLocal || allowLarge) return emptyMap()
        return buildMap {
            entries.forEachIndexed { index, entry ->
                if (entry.compressedSize > MAX_AUTO_PAGE_BYTES) {
                    put(index, entry.compressedSize)
                }
            }
        }
    }

    internal fun buildRemoteState(gid: Long, entries: List<PandaPages.Entry>, allowLarge: Boolean): PreviewState {
        if (entries.isEmpty()) return PreviewState.Unavailable
        val oversized = oversizedPagesOf(entries, fromLocal = false, allowLarge = allowLarge)
        if (!allowLarge && oversized.size == entries.size) {
            val average = entries.sumOf { it.compressedSize } / entries.size
            return PreviewState.AllPagesTooLarge(entries.size, average)
        }
        return PreviewState.Ready(
            previews = previewListOf(gid, entries.size),
            fromLocal = false,
            oversizedPages = oversized,
        )
    }

    fun invalidate(gid: Long) {
        synchronized(indexCache) {
            indexCache.remove(gid)
        }
    }

    /**
     * Resolves the preview list for restored gallery [gid].
     * Prefers local downloaded archive if present; otherwise reads only the 64 KiB ZIP directory and flags any page
     * exceeding [MAX_AUTO_PAGE_BYTES] unless [allowLarge] is true.
     */
    suspend fun loadPreviews(gid: Long, allowLarge: Boolean = false): PreviewState = withContext(Dispatchers.IO) {
        val lock = loadLocks.getOrPut(gid) { Mutex() }
        lock.withLock {
            val localArchive = fullLocalArchive(gid)
            if (localArchive != null) {
                val cachedLocal = synchronized(indexCache) { indexCache[gid] as? IndexSource.Local }
                    ?.takeIf { it.path == localArchive }
                if (cachedLocal != null) {
                    return@withLock PreviewState.Ready(previewListOf(gid, cachedLocal.pages.size), fromLocal = true)
                }
                val zip = readLocalIndex(localArchive)
                if (zip != null && zip.pages.isNotEmpty()) {
                    synchronized(indexCache) { indexCache[gid] = IndexSource.Local(localArchive, zip.pages) }
                    return@withLock PreviewState.Ready(previewListOf(gid, zip.pages.size), fromLocal = true)
                }
            }

            val cachedRemote = synchronized(indexCache) { indexCache[gid] as? IndexSource.Remote }
            if (cachedRemote != null) {
                return@withLock buildRemoteState(gid, cachedRemote.pages, allowLarge)
            }

            val gallery = RestoredGalleries[gid]?.takeIf { it.archiveUrl != null }
                ?: runSuspendCatching { PandaChaikaApi.gallery(gid) }
                    .onFailure { logcat(TAG, it) }
                    .getOrNull()
            val url = gallery?.archiveUrl ?: return@withLock PreviewState.Unavailable

            val zip = try {
                PandaPages.index(url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(TAG, e)
                null
            } ?: return@withLock PreviewState.Unavailable

            synchronized(indexCache) {
                indexCache[gid] = IndexSource.Remote(url, zip.size, zip.pages)
            }
            buildRemoteState(gid, zip.pages, allowLarge)
        }
    }

    /** Reads the raw image bytes for page [index] of [gid], preferring local archive. */
    suspend fun readPageBytes(gid: Long, index: Int): ByteArray? = withContext(Dispatchers.IO) {
        val localArchive = fullLocalArchive(gid)
        if (localArchive != null) {
            val localEntries = synchronized(indexCache) { (indexCache[gid] as? IndexSource.Local)?.takeIf { it.path == localArchive }?.pages }
                ?: readLocalIndex(localArchive)?.pages?.also { pages ->
                    synchronized(indexCache) { indexCache[gid] = IndexSource.Local(localArchive, pages) }
                }
            val entry = localEntries?.getOrNull(index)
            if (entry != null) {
                val bytes = readLocalEntry(localArchive, entry)
                if (bytes != null) return@withContext bytes
            }
        }

        var remote = synchronized(indexCache) { indexCache[gid] as? IndexSource.Remote }
        if (remote == null) {
            loadPreviews(gid, allowLarge = true)
            remote = synchronized(indexCache) { indexCache[gid] as? IndexSource.Remote }
        }
        val source = remote ?: return@withContext null
        val entry = source.pages.getOrNull(index) ?: return@withContext null
        remoteSemaphore.withPermit {
            try {
                PandaPages.read(source.url, entry, source.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(TAG, e)
                null
            }
        }
    }

    /**
     * Local archive when it holds the full gallery (1-to-1 page indices). Partial downloads hold only a subset of
     * pages, so previews keep using the remote index to show all pages and avoid mismatching cached page indices.
     */
    private fun fullLocalArchive(gid: Long): Path? {
        val info = DownloadManager.getDownloadInfo(gid) ?: return null
        if (isPartialDownload(info)) return null
        return info.archiveFile
    }

    private fun isPartialDownload(info: DownloadInfo): Boolean =
        if (info.pages > 0) PartialDownloads.count(info.gid, info.pages) != null else PartialDownloads.text(info.gid) != null

    private fun readLocalIndex(archive: Path): PandaPages.ZipIndex? = runCatching {
        ParcelFileDescriptor.AutoCloseInputStream(archive.openFileDescriptor("r")).use {
            PandaPages.indexLocal(it.channel)
        }
    }.onFailure { logcat(TAG, it) }.getOrNull()

    private fun readLocalEntry(archive: Path, entry: PandaPages.Entry): ByteArray? = runCatching {
        ParcelFileDescriptor.AutoCloseInputStream(archive.openFileDescriptor("r")).use {
            PandaPages.readLocal(it.channel, entry)
        }
    }.onFailure { logcat(TAG, it) }.getOrNull()
}
