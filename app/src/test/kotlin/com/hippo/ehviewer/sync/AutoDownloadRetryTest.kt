package com.hippo.ehviewer.sync

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.client.exception.EhException
import com.hippo.ehviewer.client.exception.GalleryUnavailableException
import com.hippo.ehviewer.client.exception.IpBannedException
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class AutoDownloadRetryTest {
    private fun plan(
        unstarted: Set<Long> = emptySet(),
        running: Map<Long, Int> = emptyMap(),
        states: Map<Long, Int>,
        online: Boolean = true,
        skip: Set<Long> = emptySet(),
        activeHere: Set<Long> = emptySet(),
    ) = AutoDownloadRetry.plan(unstarted, running, { states[it] ?: DownloadInfo.STATE_INVALID }, online, skip, activeHere::contains)

    @Test
    fun aListedDownloadIsStarted() {
        val plan = plan(unstarted = setOf(1L), states = mapOf(1L to DownloadInfo.STATE_NONE))
        assertEquals(listOf(1L), plan.start)
        assertEquals(emptySet(), plan.unstarted)
        assertEquals(mapOf(1L to 0), plan.running)
        // Still in the background: stays listed
        assertEquals(setOf(1L), plan.unstartedIfRefused)
        assertEquals(emptyMap(), plan.runningIfRefused)
    }

    @Test
    fun aFailedDownloadStartsAgainWhileOnline() {
        val plan = plan(running = mapOf(1L to 2), states = mapOf(1L to DownloadInfo.STATE_FAILED))
        assertEquals(listOf(1L), plan.start)
        assertEquals(mapOf(1L to 3), plan.running)
        assertEquals(mapOf(1L to 2), plan.runningIfRefused)
    }

    @Test
    fun aFailedDownloadWaitsForTheNetwork() {
        val plan = plan(running = mapOf(1L to 0), states = mapOf(1L to DownloadInfo.STATE_FAILED), online = false)
        assertEquals(emptyList(), plan.start)
        assertEquals(mapOf(1L to 0), plan.running)
    }

    @Test
    fun aDownloadFailingTooOftenIsLeftToTheUser() {
        val plan = plan(running = mapOf(1L to AutoDownloadRetry.MAX_RETRIES), states = mapOf(1L to DownloadInfo.STATE_FAILED))
        assertEquals(emptyList(), plan.start)
        assertEquals(emptyMap(), plan.running)
        assertEquals(listOf(1L), plan.gaveUp)
    }

    @Test
    fun finishedStoppedAndRemovedAreForgotten() {
        val plan = plan(
            running = mapOf(1L to 0, 2L to 0, 3L to 0, 4L to 1),
            states = mapOf(1L to DownloadInfo.STATE_FINISH, 2L to DownloadInfo.STATE_NONE, 4L to DownloadInfo.STATE_DOWNLOAD),
            activeHere = setOf(2L, 4L),
        )
        assertEquals(emptyList(), plan.start)
        assertEquals(mapOf(4L to 1), plan.running)
    }

    @Test
    fun oneStartedByTheUserIsFollowed() {
        val plan = plan(unstarted = setOf(1L, 2L), states = mapOf(1L to DownloadInfo.STATE_WAIT))
        assertEquals(emptyList(), plan.start)
        assertEquals(emptySet(), plan.unstarted)
        assertEquals(mapOf(1L to 0), plan.running)
    }

    @Test
    fun theOnesJustAddedAreLeftAlone() {
        // Started through the service: not in the downloads yet
        val plan = plan(unstarted = setOf(1L), running = mapOf(2L to 0), states = emptyMap(), skip = setOf(1L, 2L))
        assertEquals(emptyList(), plan.start)
        assertEquals(setOf(1L), plan.unstarted)
        assertEquals(mapOf(2L to 0), plan.running)
    }

    @Test
    fun oneCutOffByTheEndOfTheProcessStartsAgain() {
        // Read back not started after the app was killed while downloading
        val plan = plan(running = mapOf(1L to 0), states = mapOf(1L to DownloadInfo.STATE_NONE))
        assertEquals(listOf(1L), plan.start)
        assertEquals(mapOf(1L to 1), plan.running)
    }

    @Test
    fun networkUsableWithoutValidatedFlag() {
        assertTrue(AutoDownloadRetry.isNetworkUsable(hasInternet = true, isCaptivePortal = false))
        assertFalse(AutoDownloadRetry.isNetworkUsable(hasInternet = false, isCaptivePortal = false))
        assertFalse(AutoDownloadRetry.isNetworkUsable(hasInternet = true, isCaptivePortal = true))
    }

    @Test
    fun retryableTransientErrorsExcludeAuthAndBanErrors() {
        assertTrue(AutoDownloadRetry.isRetryableTransientError(IOException("reset by peer")))
        assertFalse(AutoDownloadRetry.isRetryableTransientError(IpBannedException("IP banned")))
        assertFalse(AutoDownloadRetry.isRetryableTransientError(GalleryUnavailableException("gone")))
        assertFalse(AutoDownloadRetry.isRetryableTransientError(OneDriveAuthException("expired")))
        assertFalse(AutoDownloadRetry.isRetryableTransientError(EhException("parse error")))
        assertFalse(AutoDownloadRetry.isRetryableTransientError(CancellationException("cancelled")))
    }

    @Test
    fun fillMetadataSkipsNetworkWhenPagesAlreadyKnown() = runBlocking {
        val infos = listOf(BaseGalleryInfo(gid = 1L, token = "a", pages = 20))
        var apiCalls = 0
        var detailCalls = 0
        val result = AutoDownloadRetry.fillMissingMetadata(
            infos = infos,
            fetchByApi = { apiCalls++ },
            fetchDetail = { detailCalls++ },
            delayMs = {},
        )
        assertEquals(0, apiCalls)
        assertEquals(0, detailCalls)
        assertTrue(result.failedGids.isEmpty())
        assertNull(result.error)
        assertFalse(result.usedDetailFallback)
    }

    @Test
    fun fillMetadataRetriesTransientApiErrorBeforeFallback() = runBlocking {
        val infos = listOf(BaseGalleryInfo(gid = 1L, token = "a"))
        var apiCalls = 0
        var detailCalls = 0
        val result = AutoDownloadRetry.fillMissingMetadata(
            infos = infos,
            fetchByApi = { list ->
                apiCalls++
                if (apiCalls == 1) throw IOException("stale socket")
                list.forEach { it.pages = 15 }
            },
            fetchDetail = { detailCalls++ },
            delayMs = {},
        )
        assertEquals(2, apiCalls)
        assertEquals(0, detailCalls)
        assertEquals(15, infos[0].pages)
        assertTrue(result.failedGids.isEmpty())
        assertFalse(result.usedDetailFallback)
    }

    @Test
    fun fillMetadataFallsBackToDetailPageWhenApiBanned() = runBlocking {
        val infos = listOf(
            BaseGalleryInfo(gid = 1L, token = "a"),
            BaseGalleryInfo(gid = 2L, token = "b"),
        )
        var detailCalls = 0
        val result = AutoDownloadRetry.fillMissingMetadata(
            infos = infos,
            fetchByApi = { throw IpBannedException("Sad Panda\n(without panda)") },
            fetchDetail = { info ->
                detailCalls++
                info.pages = 30
            },
            delayMs = {},
        )
        assertEquals(2, detailCalls)
        assertEquals(30, infos[0].pages)
        assertEquals(30, infos[1].pages)
        assertTrue(result.failedGids.isEmpty())
        assertNull(result.error)
        assertTrue(result.usedDetailFallback)
    }

    @Test
    fun fillMetadataSkipsRemovedGalleryDuringDetailFallback() = runBlocking {
        val infos = listOf(
            BaseGalleryInfo(gid = 1L, token = "a"),
            BaseGalleryInfo(gid = 2L, token = "b"),
        )
        val result = AutoDownloadRetry.fillMissingMetadata(
            infos = infos,
            fetchByApi = { throw IpBannedException("API banned") },
            fetchDetail = { info ->
                if (info.gid == 1L) throw GalleryUnavailableException("removed")
                info.pages = 12
            },
            delayMs = {},
        )
        assertEquals(0, infos[0].pages)
        assertEquals(12, infos[1].pages)
        assertTrue(result.failedGids.isEmpty())
        assertNull(result.error)
        assertTrue(result.usedDetailFallback)
    }

    @Test
    fun fillMetadataStopsFastOnFatalDetailErrorAndKeepsPartialSuccess() = runBlocking {
        val infos = listOf(
            BaseGalleryInfo(gid = 1L, token = "a"),
            BaseGalleryInfo(gid = 2L, token = "b"),
            BaseGalleryInfo(gid = 3L, token = "c"),
        )
        var detailCalls = 0
        val result = AutoDownloadRetry.fillMissingMetadata(
            infos = infos,
            fetchByApi = { throw IOException("api timeout") },
            fetchDetail = { info ->
                detailCalls++
                if (info.gid == 1L) {
                    info.pages = 18
                } else {
                    throw IpBannedException("IP banned on detail too")
                }
            },
            delayMs = {},
        )
        assertEquals(2, detailCalls)
        assertEquals(18, infos[0].pages)
        assertEquals(setOf(2L, 3L), result.failedGids)
        assertIs<IpBannedException>(result.error)
        assertTrue(result.usedDetailFallback)
    }

    @Test
    fun fillMetadataDoesNotFallBackWhenFallbackDisallowed() = runBlocking {
        val infos = listOf(BaseGalleryInfo(gid = 1L, token = "a"))
        var detailCalls = 0
        val authError = EhException("not logged in")
        val result = AutoDownloadRetry.fillMissingMetadata(
            infos = infos,
            fetchByApi = { throw authError },
            fetchDetail = { detailCalls++ },
            delayMs = {},
            canFallbackToDetail = { it !== authError },
        )
        assertEquals(0, detailCalls)
        assertEquals(setOf(1L), result.failedGids)
        assertEquals(authError, result.error)
        assertFalse(result.usedDetailFallback)
    }
}
