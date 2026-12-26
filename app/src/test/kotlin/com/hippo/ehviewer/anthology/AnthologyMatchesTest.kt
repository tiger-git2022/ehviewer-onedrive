package com.hippo.ehviewer.anthology

import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.chapters.ChapterTitles
import com.hippo.ehviewer.sync.CloudFavorites
import com.hippo.ehviewer.sync.IndexedGallery
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class AnthologyMatchesTest {
    private val legacyNotWord = Regex("""[^\p{L}\p{N}]+""")
    private fun legacyKey(title: String): String = legacyNotWord.replace(ChapterTitles.core(title), "")

    @Test
    fun zeroRegexKeyMatchesLegacyBehaviorAcrossEdgeCases() {
        val samples = listOf(
            "",
            "[松沢夢丹] 乳辱エージェント (COMIC 真激 2025年1月号) [中国翻訳] [DL版]",
            "[doumou] 自称不感症理系女子 小松田みちる(27) 後編 (COMIC 真激 2025年1月号)",
            "潜入捜査姦～囚われの美人姉妹～",
            "＃純愛カノジョ [DL版]",
            "[Circle] Title {Extra} 【翻訳】 （FullWidth） (HalfWidth)",
            "Unmatched [bracket (and {brace test 123",
            "Mixed CASE ＡＢＣ１２３ ⅠⅡⅢ ④",
            "新 友達の母親【第14話】",
        )
        samples.forEach { sample ->
            assertEquals(legacyKey(sample), AnthologyTitles.key(sample), "Mismatch for: $sample")
        }
    }

    @Test
    fun matchFromCacheMatchesCloudLocalLinkedShortAndPartAwareEntries() = runBlocking {
        val entries = listOf(
            TocEntry(
                label = "005",
                first = 5,
                last = 24,
                names = listOf(TocName("松沢夢丹", 0, 4)),
                title = "乳辱エージェント",
                lineStart = 0,
                lineEnd = 20,
            ),
            TocEntry(
                label = "025",
                first = 25,
                last = 44,
                names = listOf(TocName("跳馬遊鹿", 0, 4)),
                title = "妻低",
                lineStart = 21,
                lineEnd = 40,
            ),
            TocEntry(
                label = "045",
                first = 45,
                last = 64,
                names = listOf(TocName("doumou", 0, 6)),
                title = "自称不感症理系女子 小松田みちる (27)【後編】",
                lineStart = 41,
                lineEnd = 80,
            ),
            TocEntry(
                label = "065",
                first = 65,
                last = 84,
                names = emptyList(),
                title = null,
                lineStart = 81,
                lineEnd = 100,
                galleryLink = 999L to "tok999",
            ),
        )

        val cloud = CloudFavorites(
            userKey = "u",
            refreshedAt = 100L,
            slotNames = List(10) { "Slot $it" },
            galleries = listOf(
                IndexedGallery(gid = 101L, token = "t101", title = "[Matsuzawa] Nyujoku", slot = 0),
                // Short title matching artist via title
                IndexedGallery(gid = 102L, token = "t102", title = "[跳馬遊鹿] 妻低 (COMIC 真激)", slot = 1),
                // Short title with WRONG artist must not match
                IndexedGallery(gid = 103L, token = "t103", title = "[別の作者] 妻低 (COMIC 真激)", slot = 1),
                // Wrong part (前編 vs 後編) must not match
                IndexedGallery(gid = 104L, token = "t104", title = "[doumou] 自称不感症理系女子 小松田みちる(27) 前編", slot = 2),
                // Right part (後編) matches
                IndexedGallery(gid = 105L, token = "t105", title = "[doumou] 自称不感症理系女子 小松田みちる(27) 後編 [中国翻訳]", slot = 2),
                // Explicitly linked gallery
                IndexedGallery(gid = 999L, token = "tok999", title = "Linked Work", slot = 3),
            ),
            japaneseTitles = mapOf(
                101L to "[松沢夢丹] 乳辱エージェント (COMIC 真激 2025年1月号)",
            ),
        )

        val local = listOf(
            // Local-only favorite matching entry 005
            BaseGalleryInfo(gid = 201L, token = "t201", title = "[松沢夢丹] 乳辱エージェント [DL版]"),
            // Overlapping with cloud gid 101L: must not duplicate
            BaseGalleryInfo(gid = 101L, token = "t101", title = "[Matsuzawa] Nyujoku", thumbKey = "thumb101"),
        )

        val result = AnthologyMatches.matchFromCache(
            gid = 5000L,
            entries = entries,
            cloud = cloud,
            local = local,
            folderFor = { _, slot, isLoc, names, _ ->
                listOfNotNull(slot?.let { names.getOrNull(it) }, if (isLoc) "Local" else null).joinToString("、").ifEmpty { null }
            },
            localFolderFor = { _, _ -> "Local" },
        )

        val m0 = result.matches.getValue(entries[0].key)
        assertEquals(listOf(101L, 201L), m0.map { it.gid })
        assertEquals("Slot 0、Local", m0[0].favoriteFolder)
        assertEquals("thumb101", m0[0].thumbKey)
        assertEquals("Local", m0[1].favoriteFolder)

        val m1 = result.matches.getValue(entries[1].key)
        assertEquals(listOf(102L), m1.map { it.gid })

        val m2 = result.matches.getValue(entries[2].key)
        assertEquals(listOf(105L), m2.map { it.gid })

        val m3 = result.matches.getValue(entries[3].key)
        assertEquals(listOf(999L), m3.map { it.gid })
        assertEquals("Slot 3", m3[0].favoriteFolder)
    }

    @Test
    fun matchFromCacheScansLargeCollectionEfficiently() = runBlocking {
        val entries = (1..15).map { idx ->
            TocEntry(
                label = "%03d".format(idx * 20),
                first = idx * 20,
                last = idx * 20 + 19,
                names = listOf(TocName("Artist$idx", 0, 7)),
                title = "ターゲット作品タイトル$idx",
                lineStart = idx * 30,
                lineEnd = idx * 30 + 25,
            )
        }
        val galleries = ArrayList<IndexedGallery>(10_005)
        for (i in 1..10_000) {
            galleries += IndexedGallery(
                gid = i.toLong(),
                token = "tok$i",
                title = "[Author $i] Unrelated Gallery Title Number $i (COMIC 2026) [Chinese]",
                slot = i % 10,
            )
        }
        galleries += IndexedGallery(
            gid = 20_001L,
            token = "hit",
            title = "[Artist7] ターゲット作品タイトル7 (COMIC 真激) [中国翻訳]",
            slot = 4,
        )
        val cloud = CloudFavorites(userKey = "u", refreshedAt = 1L, slotNames = List(10) { "S$it" }, galleries = galleries)

        val result = AnthologyMatches.matchFromCache(
            gid = 999_999L,
            entries = entries,
            cloud = cloud,
            local = emptyList(),
            folderFor = { _, slot, _, names, _ -> slot?.let { names[it] } },
            localFolderFor = { _, _ -> "Local" },
        )

        assertEquals(listOf(20_001L), result.matches.getValue(entries[6].key).map { it.gid })
        assertTrue(result.matches.getValue(entries[0].key).isEmpty())
        assertFalse(result.matches.isEmpty())
    }
}
