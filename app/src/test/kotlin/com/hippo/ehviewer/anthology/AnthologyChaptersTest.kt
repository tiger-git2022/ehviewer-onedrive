package com.hippo.ehviewer.anthology

import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryTag
import com.ehviewer.core.model.GalleryTagGroup
import com.ehviewer.core.model.PowerStatus
import com.ehviewer.core.model.TagNamespace
import com.ehviewer.core.model.VoteStatus
import com.hippo.ehviewer.chapters.ChapterTitles
import com.hippo.ehviewer.client.keyToUrl
import com.hippo.ehviewer.sync.GidShards
import com.hippo.ehviewer.wnacg.isWnacg
import com.hippo.ehviewer.wnacg.wnacgGid
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnthologyChaptersTest {
    @Test
    fun encodeAndDecodeRoundTripsAndSeparatesFromWnacg() {
        val cases = listOf(
            Triple(1L, 1, 1),
            Triple(3045678L, 49, 68),
            Triple(3999999L, 1, 612),
            Triple(MAX_CHAPTER_PARENT_GID, MAX_CHAPTER_PAGE, MAX_CHAPTER_PAGE),
        )
        for ((parentGid, first, last) in cases) {
            val encoded = assertNotNull(AnthologyChapters.encodeGid(parentGid, first, last))
            assertTrue(encoded < -1L)
            assertTrue(isAnthologyChapter(encoded))
            assertFalse(isWnacg(encoded))
            val slice = assertNotNull(AnthologyChapters.decode(encoded))
            assertEquals(parentGid, slice.parentGid)
            assertEquals(first, slice.first)
            assertEquals(last, slice.last)
            assertEquals(last - first + 1, slice.pageCount)
            assertEquals(first - 1, slice.parentFirstIndex)
            assertEquals(last - 1, slice.parentLastIndex)
        }

        // Regular E-H gids, sentinels, and wnacg gids never decode as anthology chapters
        for (nonChapter in listOf(0L, 1L, 3045678L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, wnacgGid(1), wnacgGid(350_000))) {
            assertNull(AnthologyChapters.decode(nonChapter))
            assertFalse(isAnthologyChapter(nonChapter))
        }
        assertTrue(isWnacg(wnacgGid(350_000)))

        // Invalid page ranges or out-of-range gids return null
        assertNull(AnthologyChapters.encodeGid(0L, 1, 10))
        assertNull(AnthologyChapters.encodeGid(MAX_CHAPTER_PARENT_GID + 1, 1, 10))
        assertNull(AnthologyChapters.encodeGid(100L, 0, 10))
        assertNull(AnthologyChapters.encodeGid(100L, 20, 19))
        assertNull(AnthologyChapters.encodeGid(100L, 1, MAX_CHAPTER_PAGE + 1))
    }

    @Test
    fun thumbKeyRoundTripsAndStaysIntactInKeyToUrl() {
        val key = AnthologyChapters.thumbKeyOf(3045678L, "0123abcd45", 49)
        assertEquals(key, keyToUrl(key))
        val parsed = assertNotNull(AnthologyChapters.parseThumbKey(key))
        assertEquals(3045678L, parsed.parentGid)
        assertEquals("0123abcd45", parsed.parentToken)
        assertEquals(49, parsed.page)

        assertNull(AnthologyChapters.parseThumbKey("https://ehgt.org/ab/cd.webp"))
        assertNull(AnthologyChapters.parseThumbKey("ehv-chapter-thumb://bad"))
    }

    @Test
    fun titlesFilterAndCompareCompatibility() {
        val entry = TocEntry(
            label = "049",
            first = 49,
            last = 68,
            names = listOf(TocName("Matsuzawa Muni", 0, 14), TocName("松沢夢丹", 17, 21)),
            title = "乳辱エージェント",
            lineStart = 0,
            lineEnd = 40,
        )
        val (defTitle, jpnTitle) = AnthologyChapters.formatTitles(entry)
        assertEquals("[Matsuzawa Muni] 乳辱エージェント", defTitle)
        assertEquals("[松沢夢丹] 乳辱エージェント", jpnTitle)
        assertEquals("#3 · 松沢夢丹 (P.49–68)", AnthologyChapters.uploaderLabel(2, entry))

        // Compatible with ChapterTitles.core (ChapterCompare) and AnthologyTitles.matches (AnthologyMatches)
        assertEquals("乳辱エージェント", ChapterTitles.core(jpnTitle))
        assertTrue(AnthologyTitles.matches("乳辱エージェント", jpnTitle))
        assertTrue(AnthologyTitles.matches("乳辱エージェント", defTitle))

        val gid = assertNotNull(AnthologyChapters.encodeGid(3045678L, 49, 68))
        val slice = assertNotNull(AnthologyChapters.decode(gid))
        val item = AnthologyChapterItem(
            index = 2,
            entry = entry,
            slice = slice,
            info = BaseGalleryInfo(gid = gid, token = "0123abcd45", title = defTitle, titleJpn = jpnTitle, pages = slice.pageCount),
        )
        assertTrue(AnthologyChapters.matchesFilter(item, "松沢"))
        assertTrue(AnthologyChapters.matchesFilter(item, "muni"))
        assertTrue(AnthologyChapters.matchesFilter(item, "エージェント"))
        assertTrue(AnthologyChapters.matchesFilter(item, "55"))
        assertTrue(AnthologyChapters.matchesFilter(item, "#3"))
        assertFalse(AnthologyChapters.matchesFilter(item, "69"))
        assertFalse(AnthologyChapters.matchesFilter(item, "池竜静留"))

        // Negative virtual chapter gids shard cleanly in GidShards alongside positive E-H gids
        val gids = longArrayOf(gid, 1000L, 2000L).apply { sort() }
        val shards = GidShards.split(gids, emptyList())
        assertEquals(0, GidShards.rangeOf(shards.map { it.minGid }.toLongArray(), gid))
    }

    @Test
    fun entryIndexForPageMatchesExactStartAndRanges() {
        val entries = listOf(
            TocEntry("Cover", 1, 2, emptyList(), null, 0, 10),
            TocEntry("628", 628, 640, emptyList(), "Color", 11, 25),
            TocEntry("003", 3, 39, emptyList(), "First", 26, 40),
            TocEntry("040", 40, 627, emptyList(), "Second", 41, 55),
        )
        assertEquals(0, AnthologyChapters.entryIndexForPage(entries, 1))
        assertEquals(0, AnthologyChapters.entryIndexForPage(entries, 2))
        assertEquals(2, AnthologyChapters.entryIndexForPage(entries, 3))
        assertEquals(2, AnthologyChapters.entryIndexForPage(entries, 20))
        assertEquals(3, AnthologyChapters.entryIndexForPage(entries, 40))
        assertEquals(3, AnthologyChapters.entryIndexForPage(entries, 150))
        assertEquals(1, AnthologyChapters.entryIndexForPage(entries, 628))
        assertEquals(1, AnthologyChapters.entryIndexForPage(entries, 635))
        assertEquals(-1, AnthologyChapters.entryIndexForPage(entries, 0))
        assertEquals(-1, AnthologyChapters.entryIndexForPage(entries, 641))
    }

    @Test
    fun resolvesChapterArtistTagsFromParentTagsTocFallbackAndTitles() {
        val parentTags = listOf(
            GalleryTagGroup(
                TagNamespace.Artist,
                listOf(
                    GalleryTag("matsuzawa muni", PowerStatus.Solid, VoteStatus.None),
                    GalleryTag("doumou", PowerStatus.Solid, VoteStatus.None),
                ),
            ),
        )
        // 1. Matches parent anthology's artist tag even when EhTagDatabase is unavailable (including reversed order)
        val entryFromParent = TocEntry(
            label = "049",
            first = 49,
            last = 68,
            names = listOf(TocName("Muni Matsuzawa", 0, 14), TocName("松沢夢丹", 17, 21)),
            title = "乳辱エージェント",
            lineStart = 0,
            lineEnd = 40,
        )
        assertEquals(
            listOf(TagNamespace.Artist to "matsuzawa muni"),
            AnthologyChapters.resolveChapterCreatorTags(
                entry = entryFromParent,
                parentTagGroups = parentTags,
                titles = listOf("[松沢夢丹] 乳辱エージェント", "[Muni Matsuzawa] 乳辱エージェント"),
                findTag = { _, _ -> null },
                getTranslation = { _, _ -> null },
            ),
        )

        // 2. Falls back to TOC written artist name when neither parent nor EhTagDatabase knows it (without duplicating latin+CJK)
        val unknownEntry = TocEntry(
            label = "070",
            first = 70,
            last = 90,
            names = listOf(TocName("New Author", 0, 10), TocName("新作者", 13, 16)),
            title = "作品B",
            lineStart = 0,
            lineEnd = 30,
        )
        assertEquals(
            listOf(TagNamespace.Artist to "新作者"),
            AnthologyChapters.resolveChapterCreatorTags(
                entry = unknownEntry,
                parentTagGroups = emptyList(),
                titles = listOf("[新作者] 作品B", "[New Author] 作品B"),
                findTag = { _, _ -> null },
                getTranslation = { _, _ -> null },
            ),
        )

        // 3. Extracts artist from chapter title when opened cold (matchedEntry == null) or TOC had no separate names
        assertEquals(
            listOf(TagNamespace.Artist to "matsuzawa muni"),
            AnthologyChapters.resolveChapterCreatorTags(
                entry = null,
                parentTagGroups = emptyList(),
                titles = listOf("[松沢夢丹] 乳辱エージェント", "[Matsuzawa Muni] 乳辱エージェント"),
                findTag = { ns, name ->
                    if (ns == TagNamespace.Artist && (name == "松沢夢丹" || name.equals("Matsuzawa Muni", true))) {
                        "matsuzawa muni"
                    } else {
                        null
                    }
                },
                getTranslation = { _, _ -> null },
            ),
        )

        // 4. Cold open without DB or parent still extracts author from "[Author] Title" instead of leaving tags empty
        assertEquals(
            listOf(TagNamespace.Artist to "未知作者"),
            AnthologyChapters.resolveChapterCreatorTags(
                entry = null,
                parentTagGroups = emptyList(),
                titles = listOf("[未知作者] 作品C", "[Unknown Author] 作品C"),
                findTag = { _, _ -> null },
                getTranslation = { _, _ -> null },
            ),
        )

        // 5. Preserves fallback artist when [Circle (Artist)] resolves only Circle in DB
        assertEquals(
            listOf(
                TagNamespace.Group to "kurohonyasan",
                TagNamespace.Artist to "新画师",
            ),
            AnthologyChapters.resolveChapterCreatorTags(
                entry = null,
                parentTagGroups = emptyList(),
                titles = listOf("[くろほんやさん (新画师)] 作品D"),
                findTag = { ns, name ->
                    if (ns == TagNamespace.Group && name == "くろほんやさん") "kurohonyasan" else null
                },
                getTranslation = { _, _ -> null },
            ),
        )

        // 6. Preserves unresolved co-authors when a multi-author TOC entry only partially matches
        val coAuthorEntry = TocEntry(
            label = "100",
            first = 100,
            last = 120,
            names = listOf(TocName("松沢夢丹", 0, 4), TocName("新合作作者", 7, 12)),
            title = "合作作品",
            lineStart = 0,
            lineEnd = 30,
        )
        assertEquals(
            listOf(
                TagNamespace.Artist to "matsuzawa muni",
                TagNamespace.Artist to "新合作作者",
            ),
            AnthologyChapters.resolveChapterCreatorTags(
                entry = coAuthorEntry,
                parentTagGroups = emptyList(),
                titles = listOf("[松沢夢丹] 合作作品"),
                findTag = { ns, name ->
                    if (ns == TagNamespace.Artist && name == "松沢夢丹") "matsuzawa muni" else null
                },
                getTranslation = { _, _ -> null },
            ),
        )

        // 7. Preserves unresolved second artist in a two-artist romanized/CJK TOC entry without duplicating the matched pair
        val pairedCoAuthorEntry = TocEntry(
            label = "121",
            first = 121,
            last = 140,
            names = listOf(
                TocName("Matsuzawa Muni", 0, 14),
                TocName("松沢夢丹", 17, 21),
                TocName("New Coauthor", 24, 36),
                TocName("新合作作者", 39, 44),
            ),
            title = "合作作品2",
            lineStart = 0,
            lineEnd = 55,
        )
        assertEquals(
            listOf(
                TagNamespace.Artist to "matsuzawa muni",
                TagNamespace.Artist to "新合作作者",
            ),
            AnthologyChapters.resolveChapterCreatorTags(
                entry = pairedCoAuthorEntry,
                parentTagGroups = parentTags,
                titles = listOf("[松沢夢丹] 合作作品2"),
                findTag = { _, _ -> null },
                getTranslation = { _, _ -> null },
            ),
        )

        // 8. Handles grouped romanized-then-CJK co-authors ("A / B / A-JP / B-JP") without duplicating A as A-JP
        val groupedCoAuthorEntry = TocEntry(
            label = "141",
            first = 141,
            last = 160,
            names = listOf(
                TocName("Matsuzawa Muni", 0, 14),
                TocName("New Coauthor", 17, 29),
                TocName("松沢夢丹", 32, 36),
                TocName("新合作作者", 39, 44),
            ),
            title = "合作作品3",
            lineStart = 0,
            lineEnd = 55,
        )
        assertEquals(
            listOf(
                TagNamespace.Artist to "matsuzawa muni",
                TagNamespace.Artist to "新合作作者",
            ),
            AnthologyChapters.resolveChapterCreatorTags(
                entry = groupedCoAuthorEntry,
                parentTagGroups = parentTags,
                titles = listOf("[松沢夢丹] 合作作品3"),
                findTag = { _, _ -> null },
                getTranslation = { _, _ -> null },
            ),
        )

        // 9. Preserves unmatched co-author in unequal mixed-script list ("A / B / A-JP")
        val unequalMixedEntry = TocEntry(
            label = "161",
            first = 161,
            last = 180,
            names = listOf(
                TocName("Matsuzawa Muni", 0, 14),
                TocName("New Coauthor", 17, 29),
                TocName("松沢夢丹", 32, 36),
            ),
            title = "合作作品4",
            lineStart = 0,
            lineEnd = 45,
        )
        assertEquals(
            listOf(
                TagNamespace.Artist to "matsuzawa muni",
                TagNamespace.Artist to "new coauthor",
            ),
            AnthologyChapters.resolveChapterCreatorTags(
                entry = unequalMixedEntry,
                parentTagGroups = parentTags,
                titles = listOf("[松沢夢丹] 合作作品4"),
                findTag = { ns, name ->
                    if (ns == TagNamespace.Artist && (name == "松沢夢丹" || name == "Matsuzawa Muni")) "matsuzawa muni" else null
                },
                getTranslation = { _, _ -> null },
            ),
        )
    }
}
