package com.hippo.ehviewer.restore

import android.os.ParcelFileDescriptor
import androidx.collection.SieveCache
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.model.GalleryPreview
import com.ehviewer.core.model.V1GalleryPreview
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.chapters.PandaPages
import com.hippo.ehviewer.download.DownloadManager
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
 * To avoid excessive data usage on large archives while still giving convenient previews on normal manga:
 * - Already-downloaded archives of any size are indexed and read locally with zero network traffic.
 * - Online archives up to [MAX_AUTO_PREVIEW_BYTES] (50 MiB) automatically read only the 64 KiB ZIP central
 *   directory and fetch individual page images via HTTP Range as the user scrolls the preview grid.
 * - Larger online archives are not auto-loaded, returning [PreviewState.TooLarge] so the UI can let the user
 *   opt in manually.
 */
object PandaChaikaPreviews {
    private const val TAG = "PandaChaikaPreviews"

    const val SCHEME = "ehv-panda-preview://"
    const val TOKEN = "pandachaika"

    /** Automatic online preview size cap: 50 MiB. */
    const val MAX_AUTO_PREVIEW_BYTES = 50L * 1024 * 1024

    /** Max concurrent HTTP Range page fetches so scrolling does not flood panda.chaika.moe. */
    private const val REMOTE_CONCURRENCY = 4

    data class PreviewRef(val gid: Long, val index: Int)

    sealed interface PreviewState {
        data object Loading : PreviewState
        data class Ready(val previews: List<GalleryPreview>, val fromLocal: Boolean) : PreviewState
        data class TooLarge(val sizeBytes: Long) : PreviewState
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

    /** Whether previews should load automatically given known archive [filesize] (0 = unknown), local presence, or opt-in. */
    fun shouldAutoLoad(filesize: Long, hasLocalArchive: Boolean, allowLarge: Boolean): Boolean =
        hasLocalArchive || allowLarge || filesize <= 0L || filesize <= MAX_AUTO_PREVIEW_BYTES

    fun invalidate(gid: Long) {
        synchronized(indexCache) {
            indexCache.remove(gid)
        }
    }

    /**
     * Resolves the preview list for restored gallery [gid].
     * Prefers local downloaded archive if present; otherwise checks [MAX_AUTO_PREVIEW_BYTES] unless [allowLarge] is true.
     */
    suspend fun loadPreviews(gid: Long, allowLarge: Boolean = false): PreviewState = withContext(Dispatchers.IO) {
        val lock = loadLocks.getOrPut(gid) { Mutex() }
        lock.withLock {
            val localArchive = DownloadManager.getDownloadInfo(gid)?.archiveFile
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
                return@withLock if (allowLarge || cachedRemote.size <= MAX_AUTO_PREVIEW_BYTES) {
                    PreviewState.Ready(previewListOf(gid, cachedRemote.pages.size), fromLocal = false)
                } else {
                    PreviewState.TooLarge(cachedRemote.size)
                }
            }

            val gallery = RestoredGalleries[gid]?.takeIf { it.archiveUrl != null }
                ?: runSuspendCatching { PandaChaikaApi.gallery(gid) }
                    .onFailure { logcat(TAG, it) }
                    .getOrNull()
            val url = gallery?.archiveUrl ?: return@withLock PreviewState.Unavailable

            val knownSize = gallery.filesize
            if (!shouldAutoLoad(knownSize, hasLocalArchive = false, allowLarge = allowLarge)) {
                return@withLock PreviewState.TooLarge(knownSize)
            }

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
            if (!allowLarge && zip.size > MAX_AUTO_PREVIEW_BYTES) {
                PreviewState.TooLarge(zip.size)
            } else {
                PreviewState.Ready(previewListOf(gid, zip.pages.size), fromLocal = false)
            }
        }
    }

    /** Reads the raw compressed/uncompressed image bytes for page [index] of [gid], preferring local archive. */
    suspend fun readPageBytes(gid: Long, index: Int): ByteArray? = withContext(Dispatchers.IO) {
        val localArchive = DownloadManager.getDownloadInfo(gid)?.archiveFile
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
