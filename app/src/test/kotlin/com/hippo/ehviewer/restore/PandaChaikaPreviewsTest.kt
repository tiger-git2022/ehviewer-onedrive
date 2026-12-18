package com.hippo.ehviewer.restore

import com.hippo.ehviewer.chapters.PandaPages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PandaChaikaPreviewsTest {
    private fun entry(name: String, compressedSize: Long) = PandaPages.Entry(
        name = name,
        method = 8,
        compressedSize = compressedSize,
        offset = 0L,
    )

    @Test
    fun parsesOwnPreviewUrls() {
        val url = PandaChaikaPreviews.previewUrl(338049L, 12)
        assertEquals("ehv-panda-preview://338049/12.jpg", url)
        assertEquals(PandaChaikaPreviews.PreviewRef(338049L, 12), PandaChaikaPreviews.parsePreviewUrl(url))
        assertNull(PandaChaikaPreviews.parsePreviewUrl("https://ehgt.org/t/ab/cd.jpg"))
        assertNull(PandaChaikaPreviews.parsePreviewUrl("ehv-panda-preview://bad/0.jpg"))
        assertNull(PandaChaikaPreviews.parsePreviewUrl("ehv-panda-preview://338049/-1.jpg"))
    }

    @Test
    fun flagsOnlySinglePagesOver2MbRegardlessOfTotalArchiveSize() {
        val cap = PandaChaikaPreviews.MAX_AUTO_PAGE_BYTES
        assertEquals(2L * 1024 * 1024, cap)
        // 200 pages * 1.5 MiB = 300 MiB total archive, but every single image <= 2 MiB -> all auto-preview
        val bigTankoubon = List(200) { i -> entry("${i + 1}.jpg", 1_500_000L) }
        val state = assertIs<PandaChaikaPreviews.PreviewState.Ready>(
            PandaChaikaPreviews.buildRemoteState(100L, bigTankoubon, allowLarge = false),
        )
        assertEquals(200, state.previews.size)
        assertTrue(state.oversizedPages.isEmpty())

        // Mixed: pages 0 & 2 within 2 MiB, page 1 over 2 MiB
        val mixed = listOf(
            entry("001.jpg", cap),
            entry("002.png", cap + 512_000L),
            entry("003.jpg", 800_000L),
        )
        val mixedState = assertIs<PandaChaikaPreviews.PreviewState.Ready>(
            PandaChaikaPreviews.buildRemoteState(101L, mixed, allowLarge = false),
        )
        assertEquals(mapOf(1 to cap + 512_000L), mixedState.oversizedPages)

        // Local archive or explicit opt-in clears oversized flags
        assertTrue(PandaChaikaPreviews.oversizedPagesOf(mixed, fromLocal = true, allowLarge = false).isEmpty())
        val optedIn = assertIs<PandaChaikaPreviews.PreviewState.Ready>(
            PandaChaikaPreviews.buildRemoteState(101L, mixed, allowLarge = true),
        )
        assertTrue(optedIn.oversizedPages.isEmpty())
    }

    @Test
    fun promptsBeforeShowingGridWhenAllPagesExceed2Mb() {
        val rawScans = listOf(
            entry("001.png", 3L * 1024 * 1024),
            entry("002.png", 5L * 1024 * 1024),
        )
        val tooLarge = assertIs<PandaChaikaPreviews.PreviewState.AllPagesTooLarge>(
            PandaChaikaPreviews.buildRemoteState(200L, rawScans, allowLarge = false),
        )
        assertEquals(2, tooLarge.pageCount)
        assertEquals(4L * 1024 * 1024, tooLarge.averagePageBytes)

        // Opting in shows the full preview grid
        val ready = assertIs<PandaChaikaPreviews.PreviewState.Ready>(
            PandaChaikaPreviews.buildRemoteState(200L, rawScans, allowLarge = true),
        )
        assertEquals(2, ready.previews.size)
        assertTrue(ready.oversizedPages.isEmpty())
    }

    @Test
    fun generatesSequentialPreviewModels() {
        val list = PandaChaikaPreviews.previewListOf(12345L, 3)
        assertEquals(3, list.size)
        assertEquals(listOf(0, 1, 2), list.map { it.position })
        assertEquals(listOf("ehv-panda-preview://12345/0.jpg", "ehv-panda-preview://12345/1.jpg", "ehv-panda-preview://12345/2.jpg"), list.map { it.url })
        assertTrue(list.all { it.pToken == PandaChaikaPreviews.TOKEN })
    }
}
