package com.hippo.ehviewer.ui.main

import com.ehviewer.core.model.GalleryInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FavoriteDisplayTest {
    private val slotNames = listOf("精选", "已阅", "待看")
    private val localName = "本地收藏"
    private val toDownloadShort = "待下载"
    private val localToDownloadName = "本地收藏 · 待下载"

    private fun resolve(
        slot: Int = GalleryInfo.NOT_FAVORITED,
        name: String? = null,
        inLocal: Boolean? = false,
        inToDownload: Boolean = false,
    ) = resolveFavoriteDisplay(
        favoriteSlot = slot,
        favoriteName = name,
        inLocal = inLocal,
        inToDownload = inToDownload,
        slotNames = slotNames,
        localName = localName,
        toDownloadShort = toDownloadShort,
        localToDownloadName = localToDownloadName,
    )

    @Test
    fun unfavoritedReturnsHidden() {
        val display = resolve()
        assertFalse(display.isFavorited)
        assertNull(display.listLabel)
        assertNull(display.detailLabel)
    }

    @Test
    fun localFavoriteOnlyShowsLocalLabelAcrossSources() {
        // E-Hentai / 紳士漫畫 / PandaChika with favoriteName == null
        val display = resolve(slot = GalleryInfo.LOCAL_FAVORITED, name = null, inLocal = true, inToDownload = false)
        assertTrue(display.isFavorited)
        assertEquals("本地收藏", display.listLabel)
        assertEquals("本地收藏", display.detailLabel)
    }

    @Test
    fun localToDownloadShowsConciseListLabelAndFullDetailLabel() {
        // Split anthology chapters set favoriteName = "本地收藏 · 待下载"; Wnacg / E-Hentai / PandaChika have null
        val fromWnacgOrEh = resolve(slot = GalleryInfo.LOCAL_FAVORITED, name = null, inLocal = true, inToDownload = true)
        assertTrue(fromWnacgOrEh.isFavorited)
        assertEquals("待下载", fromWnacgOrEh.listLabel)
        assertEquals("本地收藏 · 待下载", fromWnacgOrEh.detailLabel)

        val fromAnthology = resolve(slot = GalleryInfo.LOCAL_FAVORITED, name = "本地收藏 · 待下载", inLocal = true, inToDownload = true)
        assertTrue(fromAnthology.isFavorited)
        assertEquals("待下载", fromAnthology.listLabel)
        assertEquals("本地收藏 · 待下载", fromAnthology.detailLabel)
    }

    @Test
    fun staleNotFavoritedSlotRecoversFromLiveLocalOrToDownload() {
        // e.g. History / Downloads / AnthologyChapters Frame-0 / synced galleries where GALLERIES.FAVORITE_SLOT is -2
        val localLive = resolve(slot = GalleryInfo.NOT_FAVORITED, name = null, inLocal = true, inToDownload = false)
        assertTrue(localLive.isFavorited)
        assertEquals("本地收藏", localLive.listLabel)

        val toDownloadLive = resolve(slot = GalleryInfo.NOT_FAVORITED, name = null, inLocal = false, inToDownload = true)
        assertTrue(toDownloadLive.isFavorited)
        assertEquals("待下载", toDownloadLive.listLabel)
        assertEquals("本地收藏 · 待下载", toDownloadLive.detailLabel)
    }

    @Test
    fun staleLocalFavoritedSlotClearsWhenRemovedFromDb() {
        val cleared = resolve(slot = GalleryInfo.LOCAL_FAVORITED, name = "本地收藏", inLocal = false, inToDownload = false)
        assertFalse(cleared.isFavorited)
        assertNull(cleared.listLabel)
        assertNull(cleared.detailLabel)
    }

    @Test
    fun coldStartBeforeLocalDbSnapshotFallsBackToSlotAndToDownload() {
        val localCold = resolve(slot = GalleryInfo.LOCAL_FAVORITED, name = null, inLocal = null, inToDownload = false)
        assertTrue(localCold.isFavorited)
        assertEquals("本地收藏", localCold.listLabel)

        val toDownloadCold = resolve(slot = GalleryInfo.LOCAL_FAVORITED, name = null, inLocal = null, inToDownload = true)
        assertTrue(toDownloadCold.isFavorited)
        assertEquals("待下载", toDownloadCold.listLabel)
        assertEquals("本地收藏 · 待下载", toDownloadCold.detailLabel)
    }

    @Test
    fun cloudFavoriteAndCloudPlusToDownload() {
        val cloudOnly = resolve(slot = 0, name = "精选", inLocal = false, inToDownload = false)
        assertTrue(cloudOnly.isFavorited)
        assertEquals("精选", cloudOnly.listLabel)
        assertEquals("精选", cloudOnly.detailLabel)

        val cloudFallbackName = resolve(slot = 1, name = null, inLocal = false, inToDownload = false)
        assertTrue(cloudFallbackName.isFavorited)
        assertEquals("已阅", cloudFallbackName.listLabel)

        val cloudAndToDownload = resolve(slot = 0, name = "精选", inLocal = true, inToDownload = true)
        assertTrue(cloudAndToDownload.isFavorited)
        assertEquals("待下载 · 精选", cloudAndToDownload.listLabel)
        assertEquals("精选 · 待下载", cloudAndToDownload.detailLabel)
    }
}
