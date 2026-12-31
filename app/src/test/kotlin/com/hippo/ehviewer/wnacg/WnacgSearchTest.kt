package com.hippo.ehviewer.wnacg

import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.parser.ParserUtils
import com.hippo.ehviewer.restore.BackupItem
import com.hippo.ehviewer.restore.BackupMerger
import com.hippo.ehviewer.restore.BackupMerger.Load
import com.hippo.ehviewer.restore.BackupPage
import com.hippo.ehviewer.util.foldHanVariants
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class WnacgSearchTest {
    @Test
    fun searchesWordsAndNames() {
        assertEquals(WnacgQuery("ほとりの小屋", null), WnacgQuery.fromKeyword("ほとりの小屋"))
        assertEquals(WnacgQuery("mind control", null), WnacgQuery.fromKeyword("mind control"))
        assertEquals(WnacgQuery("Some Artist Circle", null, null, listOf("Some Artist", "Circle")), WnacgQuery.fromKeyword("""a:"Some Artist$" g:"Circle$""""))
        assertEquals(WnacgQuery("blue archive", "ZH"), WnacgQuery.fromKeyword("""parody:"blue archive$" l:chinese$"""))
        // Left out: the site cannot leave out
        assertEquals(WnacgQuery("word", null), WnacgQuery.fromKeyword("""word -f:"big breasts$""""))
    }

    @Test
    fun namesAsTheTitlesWriteThem() {
        val names = mapOf("yamashita kurowo" to "山下クロヲ")
        val nameOf = { _: String, value: String -> names[value] ?: value }
        assertEquals(WnacgQuery("山下クロヲ", null, null, listOf("山下クロヲ")), WnacgQuery.fromKeyword("""a:"yamashita kurowo$"""", nameOf))
        assertEquals(WnacgQuery("山下クロヲ other", null, WnacgName("a", "other", 6), listOf("山下クロヲ", "other")), WnacgQuery.fromKeyword("""artist:"yamashita kurowo$" a:other$""", nameOf))
        // Without the tag database: as the tag, to be guessed from the titles
        val unwritten = WnacgName("a", "yamashita kurowo")
        assertEquals(WnacgQuery("yamashita kurowo", null, unwritten, listOf("yamashita kurowo")), WnacgQuery.fromKeyword("""a:"yamashita kurowo$""""))
        assertEquals(
            WnacgQuery("山下クロヲ word", null, null, listOf("山下クロヲ")),
            WnacgQuery("yamashita kurowo word", null, unwritten, listOf("yamashita kurowo")).withName("山下クロヲ"),
        )
        // The name of the tag, not the same letters in a word before it
        val fox = WnacgQuery.fromKeyword("""fox a:x$""")!!
        assertEquals(WnacgQuery("fox x", null, WnacgName("a", "x", 4), listOf("x")), fox)
        assertEquals(WnacgQuery("fox 名前", null, null, listOf("名前")), fox.withName("名前"))
    }

    @Test
    fun onlyAlbumsWithTheNameInTheirBrackets() {
        val mo = WnacgQuery("も", null, null, listOf("も"))
        assertTrue(mo.accepts("[も] fanbox 2026年10月分 [中国翻訳]"))
        assertTrue(mo.accepts("(C108) [サークル (も)] タイトル"))
        assertTrue(mo.accepts("[汉化组] [サークル (他人、も)] タイトル"))
        assertTrue(mo.accepts("【も】タイトル"))
        // The name in the title, not in its brackets: an album of another
        assertFalse(mo.accepts("(C108) [あんぷらりあ (ki-51)] アイオワさんはもっとヤりたい! (艦隊これくしょん -艦これ-)"))
        assertFalse(mo.accepts("[江成] [全26P]おうちデートのつもりだったのに"))
        val kurowo = WnacgQuery("山下クロヲ word", null, null, listOf("山下クロヲ"))
        assertTrue(kurowo.accepts("[くろほんやさん (山下 クロヲ)] メスガキ×無知×鞭 [DL版]"))
        assertTrue(WnacgQuery("Some Artist Circle", null, null, listOf("Some Artist", "Circle")).accepts("[circle (some artist)] title"))
        // Words, parodies: anywhere
        assertTrue(WnacgQuery("blue archive", null).accepts("title (ブルーアーカイブ)"))
        // In Simplified Chinese characters, to compare
        assertEquals(setOf("サークル(作者)", "サークル", "作者", "中国翻译"), bracketNames("[サークル (作者)] title [中国翻訳]"))
    }

    @Test
    fun namesInSimplifiedOrTraditionalCharactersAlike() {
        // The tag database writes the name in Simplified Chinese, the titles in Japanese
        val oka = WnacgQuery("爱上陆", null, null, listOf("爱上陆"))
        assertTrue(oka.accepts("[巽飛呂彦、愛上陸] 催眠性指導"))
        assertTrue(oka.accepts("[50on! (愛上陸)] 催眠性指導"))
        assertTrue(WnacgQuery("愛上陸", null, null, listOf("愛上陸")).accepts("[爱上陆] 标题"))
        assertFalse(oka.accepts("[愛上] 愛上陸"))
        assertEquals("爱上陆", foldHanVariants("愛上陸"))
        assertEquals(foldHanVariants("樱"), foldHanVariants("桜"))
        assertEquals("山下クロヲ abc", foldHanVariants("山下クロヲ abc"))
    }

    @Test
    fun theNameAsTheTitlesWriteIt() {
        val titles = listOf(
            "[くろほんやさん (山下クロヲ)] メスガキ×無知×鞭 [DL版]",
            "(C104) [くろほんやさん (山下クロヲ、ねこ電力)] トモダチのママ [中国翻訳]",
            "[くろほんやさん (ねこ電力)] J○姪っ子の弱味を握ってから…",
            "[くろほんやさん (山下クロヲ)] トモダチのママ2",
            "[Kurohonyasan (Yamashita Kurowo)] Mesugaki [English]",
        )
        assertEquals("山下クロヲ", guessWrittenName(WnacgName("a", "yamashita kurowo"), titles))
        assertEquals("くろほんやさん", guessWrittenName(WnacgName("g", "kurohonyasan"), titles))
        assertEquals("作者", guessWrittenName(WnacgName("artist", "sakusha"), listOf("[作者] 本", "[作者] 本2", "[Sakusha] Book")))
        // Latin letters only, or no one name for most: none
        assertNull(guessWrittenName(WnacgName("a", "x"), listOf("[Kurohonyasan (Yamashita Kurowo)] Mesugaki")))
        assertNull(guessWrittenName(WnacgName("a", "x"), listOf("[A] 本", "[B] 本", "[C] 本")))
        // As many of two: none
        assertNull(guessWrittenName(WnacgName("a", "x"), listOf("[作者] 本", "[別人] 本")))
    }

    @Test
    fun cannotSearchOtherTags() {
        assertNull(WnacgQuery.fromKeyword("""f:"big breasts$""""))
        assertNull(WnacgQuery.fromKeyword("""word f:"big breasts$""""))
        assertNull(WnacgQuery.fromKeyword("""word l:korean$"""))
        assertNull(WnacgQuery.fromKeyword("""l:chinese$"""))
        assertNull(WnacgQuery.fromKeyword("""-word"""))
    }

    @Test
    fun languagesOfAlbums() {
        assertEquals(true, WnacgQuery.languageMatches(null, "JA"))
        assertEquals(true, WnacgQuery.languageMatches("ZH", null))
        assertEquals(false, WnacgQuery.languageMatches("ZH", "JA"))
        assertEquals(true, WnacgQuery.languageMatches("-ZH", "JA"))
        assertEquals(true, WnacgQuery.languageMatches("-ZH", "EN"))
        assertEquals(false, WnacgQuery.languageMatches("-ZH", "ZH"))
        assertEquals(false, WnacgQuery.languageMatches("-ZH", null))
        assertEquals(true, WnacgQuery.languageMatches("EN", "EN"))
        assertEquals(false, WnacgQuery.languageMatches("EN", null))
    }

    @Test
    fun albumsAsGalleries() {
        val info = com.hippo.ehviewer.chapters.Wnacg.Album(402119, "[A] Title [中国翻訳]", 91, "https://t/a.webp", 0, 1).toGalleryInfo()
        assertEquals(-402119L, info.gid)
        assertEquals(WNACG_TOKEN, info.token)
        assertEquals(EhUtils.DOUJINSHI, info.category)
        assertEquals("ZH", info.simpleLanguage)
        assertEquals(true, info.isWnacg)
        assertEquals(402119L, info.wnacgAid)
    }

    @Test
    fun aTranslationShowsNextToTheOriginal() = runBlocking {
        val merger = merger(listOf(album(1, 950, "[A] Title [中国翻訳]"), album(2, 850, "[A] Other [中国翻訳]")))
        // E-Hentai lists the Japanese original of the first, and the Chinese translation of the second
        val page = listOf(eh(10, 1000, "[A] Title"), eh(11, 900, "[A] Other [中国翻訳] [Group]", "ZH"), eh(12, 800, "x"))
        assertEquals(listOf(10L, -1, 11, 12), merger.merge(Load.Refresh, null, page, null, null).map { it.gid })
    }

    @Test
    fun theSameWorkOfEHentaiIsNotShownAgain() = runBlocking {
        val merger = merger(
            listOf(
                // Its Chinese name after a ｜, its translators
                album(1, 990, "[なごやか次郎] 君は可愛い王子様 (COMIC 快楽天ビースト 2026年5月号)｜你是可爱的王子殿下 [迟远个人汉化] [DL版]", 30),
                // Its language not told, the magazine not in its title, a page more
                album(2, 970, "[なごやか次郎] 甘えたっていいんですよ", 33, category = 6),
                // Another work of the artist
                album(3, 960, "[なごやか次郎] スーパーラブパワー [中国翻訳]", 167),
                // A part of the same name in brackets, not of the same pages
                album(4, 950, "[A] Title (後編) [中国翻訳]", 40),
                // The same words but for "~-" and "～", of other pages
                album(5, 920, "[むちむちおうめ (むちおう)] 坊ちゃん、お乳の時間です。~クールな吸血鬼メイドを孕ませた夜~- [中国翻訳]", 40),
                // The magazine not in its title, 7 pages more (the ads of its translators)
                album(7, 902, "[B] Work [中国翻訳]", 27),
            ),
        )
        val page = listOf(
            eh(10, 1000, "[なごやか次郎] 君は可愛い王子様 (COMIC 快楽天ビースト 2026年5月号) [中国翻訳] [DL版]", "ZH", 30),
            eh(11, 980, "[なごやか次郎]甘えたっていいんですよ (COMIC 快楽天ビースト 2025年9月号) [中国翻訳] [DL版]", "ZH", 32),
            eh(12, 955, "[A] Title (前編) [中国翻訳]", "ZH", 20),
            eh(14, 930, "[むちむちおうめ (むちおう)] 坊ちゃん、お乳の時間です。～クールな吸血鬼メイドを孕ませた夜～ [中国翻訳]", "ZH", 47),
            eh(15, 910, "[B] Work (COMIC X 2025年1月号) [中国翻訳]", "ZH", 20),
            eh(13, 900, "x"),
        )
        assertEquals(listOf(10L, 11, -3, 12, -4, 14, 15, 13), merger.merge(Load.Refresh, null, page, null, null).map { it.gid })
    }

    @Test
    fun theJapaneseTitlesAreAskedOnlyWhenNeeded() = runBlocking {
        var asked = 0
        val merger = BackupMerger(
            accept = { true },
            sources = listOf { BackupPage(listOf(item(album(1, 950, "[A] 日本語 [中国翻訳]"))), listOf(minutes(950)), hasNext = false) },
            onFound = {},
            maxPages = 5,
            titleKeys = ::wnacgTitleKeys,
            moreTitles = { page ->
                asked++
                page.associate { it.gid to listOf("[A] 日本語 [中国翻訳]") }
            },
        )
        // The list told the English title only; the API tells the Japanese one: the same, left out
        val page = listOf(eh(10, 1000, "[A] English [Chinese]", "ZH"), eh(11, 900, "y"))
        assertEquals(listOf(10L, 11), merger.merge(Load.Refresh, null, page, null, null).map { it.gid })
        assertEquals(1, asked)
    }

    @Test
    fun aCheckAskedForIsTold() = runBlocking {
        var told: Throwable? = null
        val merger = BackupMerger<com.hippo.ehviewer.chapters.Wnacg.Album>(
            accept = { true },
            sources = listOf { throw com.hippo.ehviewer.chapters.Wnacg.BlockedException() },
            onFound = {},
            maxPages = 5,
            onError = { told = it },
        )
        // The page of E-Hentai shows alone, and the check is told
        val page = listOf(eh(10, 1000, "a"), eh(11, 900, "b"))
        assertEquals(listOf(10L, 11), merger.merge(Load.Refresh, null, page, null, null).map { it.gid })
        assertEquals(true, told is com.hippo.ehviewer.chapters.Wnacg.BlockedException)
    }

    private fun merger(albums: List<com.hippo.ehviewer.chapters.Wnacg.Album>) = BackupMerger(
        accept = { true },
        sources = listOf { BackupPage(albums.map(::item), albums.map { it.created }, hasNext = false) },
        onFound = {},
        maxPages = 5,
        titleKeys = ::wnacgTitleKeys,
        moreKeys = ::wnacgChineseKeys,
        samePages = ::wnacgSamePages,
    )

    private fun item(album: com.hippo.ehviewer.chapters.Wnacg.Album) = BackupItem(album, album.toGalleryInfo(), album.created)

    private fun album(aid: Long, minutes: Long, title: String, pages: Int = 20, category: Int = 1) =
        com.hippo.ehviewer.chapters.Wnacg.Album(aid, title, pages, null, minutes(minutes), category)

    private fun eh(gid: Long, minutes: Long, title: String, language: String? = null, pages: Int = 20) = BaseGalleryInfo(
        gid = gid,
        token = "t$gid",
        title = title,
        posted = ParserUtils.formatDate(minutes(minutes)),
        simpleLanguage = language,
        pages = pages,
    )

    private fun minutes(minutes: Long) = 1_700_000_000_000L + minutes * 60_000
}
