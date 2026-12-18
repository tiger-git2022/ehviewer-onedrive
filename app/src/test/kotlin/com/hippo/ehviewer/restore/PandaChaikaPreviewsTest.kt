package com.hippo.ehviewer.restore

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PandaChaikaPreviewsTest {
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
    fun autoLoadRespects50MbCapAndOverrides() {
        val cap = PandaChaikaPreviews.MAX_AUTO_PREVIEW_BYTES
        assertEquals(50L * 1024 * 1024, cap)
        // <= 50 MiB auto-loads
        assertTrue(PandaChaikaPreviews.shouldAutoLoad(10L * 1024 * 1024, hasLocalArchive = false, allowLarge = false))
        assertTrue(PandaChaikaPreviews.shouldAutoLoad(cap, hasLocalArchive = false, allowLarge = false))
        // Unknown size (0) lets index() probe Content-Range before deciding
        assertTrue(PandaChaikaPreviews.shouldAutoLoad(0L, hasLocalArchive = false, allowLarge = false))
        // > 50 MiB does not auto-load online
        assertFalse(PandaChaikaPreviews.shouldAutoLoad(cap + 1, hasLocalArchive = false, allowLarge = false))
        // Local downloaded archive or explicit opt-in always loads
        assertTrue(PandaChaikaPreviews.shouldAutoLoad(cap * 10, hasLocalArchive = true, allowLarge = false))
        assertTrue(PandaChaikaPreviews.shouldAutoLoad(cap * 10, hasLocalArchive = false, allowLarge = true))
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
