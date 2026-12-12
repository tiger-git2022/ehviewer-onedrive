package com.hippo.ehviewer.sync

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.client.exception.CloudflareBypassException
import com.hippo.ehviewer.client.exception.FatalException
import com.hippo.ehviewer.client.exception.GalleryUnavailableException
import com.hippo.ehviewer.client.exception.IpBannedException
import com.hippo.ehviewer.client.exception.NotLoggedInException
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * Fork: what [AutoDownload] does with the galleries it added that are not downloaded yet, when the network comes back
 * or the app comes to the front. Kept apart from it so it can be tested without Android.
 */
internal object AutoDownloadRetry {
    /** Times a failed download is started again by itself; after that it is left to the user. */
    const val MAX_RETRIES = 5

    /** Delay before retrying a single transient network/timeout error. */
    const val TRANSIENT_RETRY_DELAY_MS = 1_500L

    /** Interval between consecutive HTML detail fallback requests to respect E-Hentai rate limits. */
    const val DETAIL_FALLBACK_INTERVAL_MS = 1_000L

    /**
     * [unstarted]: listed while Android did not let the app start a download from the background. [running]: started,
     * with the times a failed one was started again. [stateOf]: the [DownloadInfo] state of a gallery,
     * [DownloadInfo.STATE_INVALID] once the user removed it. [online]: the network works now. [skip]: just added,
     * left for the next time. [activeHere]: the download was waiting or downloading in this process; one that is not
     * started now was stopped by the user then, while one of [running] not started otherwise was cut off by the end
     * of the process before (the downloads are read back not started).
     */
    data class Plan(
        /** To start now: the unstarted, and the failed or cut off ones while [online]. */
        val start: List<Long>,
        val unstarted: Set<Long>,
        val running: Map<Long, Int>,
        /** [unstarted] and [running] if starting [start] is refused: nothing was started. */
        val unstartedIfRefused: Set<Long>,
        val runningIfRefused: Map<Long, Int>,
        /** Fork: failed downloads that just hit [MAX_RETRIES] and were dropped from auto retry. */
        val gaveUp: List<Long> = emptyList(),
    )

    /** Fork: result of filling missing gallery metadata (pages, thumb, titles) via API with HTML detail fallback. */
    data class MetadataFillResult(
        val failedGids: Set<Long>,
        val error: Throwable?,
        val usedDetailFallback: Boolean,
    )

    /**
     * Fork: whether a network should be treated as usable for auto-download retries.
     * Deliberately does NOT require `NET_CAPABILITY_VALIDATED`: VPN/proxy nodes frequently fail Android's Google
     * captive-portal 204 probe while E-Hentai and OneDrive work normally.
     */
    fun isNetworkUsable(hasInternet: Boolean, isCaptivePortal: Boolean): Boolean = hasInternet && !isCaptivePortal

    /** Fork: transient network/timeout failures worth one quick retry on a fresh socket (e.g. after switching nodes). */
    fun isRetryableTransientError(e: Throwable): Boolean {
        if (e is CancellationException) return false
        if (e is FatalException || e is IpBannedException || e is NotLoggedInException ||
            e is CloudflareBypassException || e is GalleryUnavailableException || e is OneDriveAuthException
        ) {
            return false
        }
        return e is HttpRequestTimeoutException ||
            e is ConnectTimeoutException ||
            e is SocketTimeoutException ||
            e is IOException ||
            e is kotlinx.io.IOException
    }

    /**
     * Fork: fills metadata (`pages > 0`) for galleries missing it. Tries the batch API first (with 1 transient retry);
     * if the API fails (e.g. `s.exhentai.org/api.php` or `api.e-hentai.org/api.php` blocked/banned on a proxy node
     * while HTML detail pages still work), falls back to fetching each gallery's detail page.
     */
    suspend fun fillMissingMetadata(
        infos: List<BaseGalleryInfo>,
        fetchByApi: suspend (List<BaseGalleryInfo>) -> Unit,
        fetchDetail: suspend (BaseGalleryInfo) -> Unit,
        delayMs: suspend (Long) -> Unit,
        isExternal: (Long) -> Boolean = { false },
        canFallbackToDetail: (Throwable) -> Boolean = { it !is NotLoggedInException },
        isFatalStop: (Throwable) -> Boolean = {
            it is IpBannedException || it is CloudflareBypassException || it is NotLoggedInException
        },
        isUnavailable: (Throwable) -> Boolean = { it is GalleryUnavailableException },
        isRetryable: (Throwable) -> Boolean = ::isRetryableTransientError,
    ): MetadataFillResult {
        val needMeta = infos.filter { it.pages <= 0 && !isExternal(it.gid) }
        if (needMeta.isEmpty()) return MetadataFillResult(emptySet(), null, usedDetailFallback = false)

        val apiError = runWithTransientRetry(isRetryable, delayMs) { fetchByApi(needMeta) }
        if (apiError == null) {
            return MetadataFillResult(emptySet(), null, usedDetailFallback = false)
        }
        if (!canFallbackToDetail(apiError)) {
            return MetadataFillResult(needMeta.mapTo(HashSet()) { it.gid }, apiError, usedDetailFallback = false)
        }

        val remaining = needMeta.filter { it.pages <= 0 }
        val failed = HashSet<Long>()
        var firstDetailError: Throwable? = null
        var consecutiveFailures = 0
        for ((index, info) in remaining.withIndex()) {
            if (index > 0) delayMs(DETAIL_FALLBACK_INTERVAL_MS)
            val detailError = runWithTransientRetry(isRetryable, delayMs) { fetchDetail(info) }
            if (detailError == null) {
                consecutiveFailures = 0
                continue
            }
            if (isUnavailable(detailError)) {
                // Removed gallery on E-Hentai: leave pages = 0 and continue with the rest
                consecutiveFailures = 0
                continue
            }
            if (firstDetailError == null) firstDetailError = detailError
            failed += info.gid
            consecutiveFailures++
            if (isFatalStop(detailError) || consecutiveFailures >= 2) {
                for (j in (index + 1) until remaining.size) {
                    if (remaining[j].pages <= 0) failed += remaining[j].gid
                }
                break
            }
        }
        return MetadataFillResult(
            failedGids = failed,
            error = firstDetailError ?: if (failed.isNotEmpty()) apiError else null,
            usedDetailFallback = true,
        )
    }

    private suspend fun runWithTransientRetry(
        isRetryable: (Throwable) -> Boolean,
        delayMs: suspend (Long) -> Unit,
        block: suspend () -> Unit,
    ): Throwable? {
        try {
            block()
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!isRetryable(e)) return e
            delayMs(TRANSIENT_RETRY_DELAY_MS)
            return try {
                block()
                null
            } catch (retryError: CancellationException) {
                throw retryError
            } catch (retryError: Throwable) {
                retryError
            }
        }
    }

    fun plan(
        unstarted: Set<Long>,
        running: Map<Long, Int>,
        stateOf: (Long) -> Int,
        online: Boolean,
        skip: Set<Long> = emptySet(),
        activeHere: (Long) -> Boolean = { false },
    ): Plan {
        val start = ArrayList<Long>()
        val newUnstarted = HashSet<Long>()
        val newRunning = HashMap<Long, Int>()
        val refusedUnstarted = HashSet<Long>()
        val refusedRunning = HashMap<Long, Int>()
        val gaveUp = ArrayList<Long>()
        unstarted.forEach { gid ->
            if (gid in skip) {
                newUnstarted += gid
                refusedUnstarted += gid
                return@forEach
            }
            when (stateOf(gid)) {
                // Removed by the user
                DownloadInfo.STATE_INVALID -> Unit
                DownloadInfo.STATE_NONE -> {
                    start += gid
                    newRunning[gid] = 0
                    refusedUnstarted += gid
                }
                // Started by the user meanwhile
                else -> {
                    newRunning[gid] = 0
                    refusedRunning[gid] = 0
                }
            }
        }
        running.forEach { (gid, tries) ->
            if (gid in skip) {
                newRunning[gid] = tries
                refusedRunning[gid] = tries
                return@forEach
            }
            val state = stateOf(gid)
            when {
                state == DownloadInfo.STATE_WAIT || state == DownloadInfo.STATE_DOWNLOAD -> {
                    newRunning[gid] = tries
                    refusedRunning[gid] = tries
                }
                // Stopped by the user
                state == DownloadInfo.STATE_NONE && activeHere(gid) -> Unit
                // Failed, or cut off by the end of the process
                state == DownloadInfo.STATE_FAILED || state == DownloadInfo.STATE_NONE -> when {
                    // Given up: the user can start it again from the downloads
                    tries >= MAX_RETRIES -> gaveUp += gid
                    // Without network it would only fail again and use up a try
                    !online -> {
                        newRunning[gid] = tries
                        refusedRunning[gid] = tries
                    }
                    else -> {
                        start += gid
                        newRunning[gid] = tries + 1
                        refusedRunning[gid] = tries
                    }
                }
                // Finished, or removed by the user
                else -> Unit
            }
        }
        return Plan(start, newUnstarted, newRunning, refusedUnstarted, refusedRunning, gaveUp)
    }
}
