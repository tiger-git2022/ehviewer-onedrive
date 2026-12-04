package com.hippo.ehviewer.ui.main

import com.hippo.ehviewer.ui.legacy.computeCommentImageBounds
import com.hippo.ehviewer.ui.legacy.computeInitialCommentImageBounds
import com.hippo.ehviewer.ui.legacy.normalizeCommentImageUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CommentImageTest {
    @Test
    fun normalizeUrls() {
        assertEquals("https://ehgt.org/t/ab/cd/x.jpg", normalizeCommentImageUrl("  https://ehgt.org/t/ab/cd/x.jpg "))
        assertEquals("https://ehgt.org/t/ab/cd/x.jpg", normalizeCommentImageUrl("//ehgt.org/t/ab/cd/x.jpg"))
        assertEquals("https://exhentai.org/t/ab/cd/x.jpg", normalizeCommentImageUrl("/t/ab/cd/x.jpg") { "exhentai.org" })
        assertEquals("", normalizeCommentImageUrl("   "))
    }

    @Test
    fun boundsPreserveAspectRatioAndClampToContainer() {
        // 3x density phone, 960px wide comment body, 1080px max height
        assertEquals(96 to 96, computeCommentImageBounds(32, 32, density = 3f, maxWidthPx = 960, maxHeightPx = 1080))
        assertEquals(600 to 849, computeCommentImageBounds(200, 283, density = 3f, maxWidthPx = 960, maxHeightPx = 1080))
        // Wide landscape image clamps to maxWidthPx while keeping 16:9 ratio
        assertEquals(960 to 540, computeCommentImageBounds(1920, 1080, density = 3f, maxWidthPx = 960, maxHeightPx = 1080))
        // Tall portrait image clamps to maxHeightPx while keeping 1:2 ratio
        assertEquals(540 to 1080, computeCommentImageBounds(1000, 2000, density = 3f, maxWidthPx = 960, maxHeightPx = 1080))
        // Zero/invalid source dimensions never produce 0x0 bounds
        val (fallbackW, fallbackH) = computeCommentImageBounds(0, 0, density = 3f, maxWidthPx = 960, maxHeightPx = 1080)
        assertTrue(fallbackW > 0 && fallbackH > 0)
    }

    @Test
    fun initialBoundsHandleEhThumbAndZeroSafely() {
        // Standard EH thumb URL: 800x1200 scaled into 200x300 CSS px -> at 3x density, 600x900 px
        assertEquals(
            600 to 900,
            computeInitialCommentImageBounds(
                "https://ehgt.org/t/ab/cd/abcdef-12345-800-1200-jpg_l.jpg",
                density = 3f,
                maxWidthPx = 960,
                maxHeightPx = 1080,
            ),
        )
        // Malformed/coincidental URL with 0 dimension must never return 0x0 bounds
        val (w, h) = computeInitialCommentImageBounds(
            "https://example.com/a-b-0-100-foo_0.jpg",
            density = 3f,
            maxWidthPx = 960,
            maxHeightPx = 1080,
        )
        assertTrue(w > 0 && h > 0)
    }

    @Test
    fun translatedCommentPreservesOriginalImagesAndImageLinks() {
        assertEquals(
            "感谢上传！",
            mergeTranslatedCommentHtml("感谢上传！", "Thanks for uploading!"),
        )
        assertEquals(
            "看第 5 页<br><img src=\"https://i.imgur.com/abc.png\" />",
            mergeTranslatedCommentHtml(
                "看第 5 页",
                "Look at page 5<br /><img src=\"https://i.imgur.com/abc.png\" />",
            ),
        )
        assertEquals(
            "原版在这里：<br><a href=\"https://exhentai.org/g/1/a/\"><img src=\"https://s.exhentai.org/t/1.jpg\" /></a> <img src=\"https://i.imgur.com/2.png\">",
            mergeTranslatedCommentHtml(
                "原版在这里：",
                "Original here:<br><a href=\"https://exhentai.org/g/1/a/\"><img src=\"https://s.exhentai.org/t/1.jpg\" /></a><br><img src=\"https://i.imgur.com/2.png\">",
            ),
        )
        // Escapes HTML characters in translated text without breaking appended original image tags
        assertEquals(
            "A &lt; B &amp; C<br>第二行<br><img src=\"https://example.com/x.webp\">",
            mergeTranslatedCommentHtml(
                "A < B & C\n第二行",
                "A < B & C<br><img src=\"https://example.com/x.webp\">",
            ),
        )
    }
}
