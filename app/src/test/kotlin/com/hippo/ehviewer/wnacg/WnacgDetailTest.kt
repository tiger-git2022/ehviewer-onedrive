package com.hippo.ehviewer.wnacg

import com.ehviewer.core.model.TagNamespace
import com.hippo.ehviewer.chapters.Wnacg
import com.hippo.ehviewer.client.TitleCreators
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.restore.PandaChaikaQuery
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WnacgDetailTest {
    private val fakeDb = mapOf(
        "a" to mapOf(
            "yamashita kurowo" to "山下クロヲ",
            "matsuzawa muni" to "松沢夢丹",
            "nagoyaka jirou" to "なごやか次郎",
        ),
        "g" to mapOf(
            "kurohonyasan" to "くろほんやさん",
        ),
        "cos" to mapOf(
            "enako" to "えなこ",
        ),
        "f" to mapOf(
            "big breasts" to "巨乳",
        ),
        "l" to mapOf(
            "chinese" to "中文",
        ),
    )

    private fun findTag(ns: TagNamespace, name: String): String? =
        ns.prefix?.let { fakeDb[it] }?.let { TitleCreators.matchTagMap(it, name) }

    private fun isNonCreator(name: String): Boolean =
        TitleCreators.matchesAnyNamespace(fakeDb, TitleCreators.NON_CREATOR_NAMESPACES, name)

    @Test
    fun movesAuthorAndGroupOutOfTempIntoProperNamespaces() {
        val groups = wnacgTagGroups(
            title = "[くろほんやさん (山下クロヲ)] メスガキ×無知×鞭 [中国翻訳] [DL版]",
            rawTags = listOf("山下クロヲ", "くろほんやさん", "巨乳", "中文", "純愛"),
            category = 1,
            findTag = ::findTag,
            isNonCreatorInDb = ::isNonCreator,
        )
        assertEquals(
            mapOf(
                TagNamespace.Group to listOf("kurohonyasan"),
                TagNamespace.Artist to listOf("yamashita kurowo"),
                TagNamespace.Temp to listOf("巨乳", "中文", "純愛"),
            ),
            groups.associate { it.namespace to it.tags.map { t -> t.text } },
        )
    }

    @Test
    fun movesUnknownTitleAuthorOutOfTempWithoutTagDatabase() {
        val groups = wnacgTagGroups(
            title = "[新社团 (某新画师)] 新作 [中国翻訳]",
            rawTags = listOf("某新画师", "巨乳", "纯爱"),
            category = 1,
            findTag = { _, _ -> null },
            isNonCreatorInDb = { false },
        )
        assertEquals(
            mapOf(
                TagNamespace.Group to listOf("新社团"),
                TagNamespace.Artist to listOf("某新画师"),
                TagNamespace.Temp to listOf("巨乳", "纯爱"),
            ),
            groups.associate { it.namespace to it.tags.map { t -> t.text } },
        )
    }

    @Test
    fun classifiesUnbracketedArtistTagFromDatabaseAndSkipsContentTags() {
        val groups = wnacgTagGroups(
            title = "[某汉化组] 没有作者括号的标题",
            rawTags = listOf("松沢夢丹", "巨乳", "中文", "纯爱", "短篇"),
            category = 9,
            findTag = ::findTag,
            isNonCreatorInDb = ::isNonCreator,
        )
        assertEquals(
            mapOf(
                TagNamespace.Artist to listOf("matsuzawa muni"),
                TagNamespace.Temp to listOf("巨乳", "中文", "纯爱", "短篇"),
            ),
            groups.associate { it.namespace to it.tags.map { t -> t.text } },
        )
    }

    @Test
    fun extractsAuthorFromTitleWhenWnacgTagsOmittedIt() {
        val groups = wnacgTagGroups(
            title = "[迟远个人汉化] [なごやか次郎] 君は可愛い王子様 [DL版]",
            rawTags = listOf("純愛"),
            category = 1,
            findTag = ::findTag,
            isNonCreatorInDb = ::isNonCreator,
        )
        assertEquals(
            mapOf(
                TagNamespace.Artist to listOf("nagoyaka jirou"),
                TagNamespace.Temp to listOf("純愛"),
            ),
            groups.associate { it.namespace to it.tags.map { t -> t.text } },
        )
    }

    @Test
    fun classifiesCosplayCategoryIntoCosplayerNamespace() {
        val groups = wnacgTagGroups(
            title = "[えなこ] 写真集 [中国翻訳]",
            rawTags = listOf("えなこ", "全彩"),
            category = 3,
            findTag = ::findTag,
            isNonCreatorInDb = ::isNonCreator,
        )
        assertEquals(
            mapOf(
                TagNamespace.Cosplayer to listOf("enako"),
                TagNamespace.Temp to listOf("全彩"),
            ),
            groups.associate { it.namespace to it.tags.map { t -> t.text } },
        )
    }

    @Test
    fun albumToGalleryInfoExtractsCreatorSimpleTags() {
        val info = Wnacg.Album(402119, "[Circle (Artist)] Title [中国翻訳]", 50, null, 0, 1).toGalleryInfo()
        assertEquals(listOf("group:circle", "artist:artist"), info.simpleTags)
    }

    @Test
    fun nonAsciiArtistTagSearchWorksAcrossWnacgAndPandaChaika() {
        val lub = ListUrlBuilder(mode = ListUrlBuilder.MODE_TAG, keyword = "artist:某新画师")
        val wnacgQuery = WnacgQuery.of(lub)
        assertEquals(WnacgQuery("某新画师", null, WnacgName("artist", "某新画师"), listOf("某新画师")), wnacgQuery)
        assertTrue(wnacgQuery!!.accepts("[社团 (某新画师)] 标题"))

        val pandaQuery = PandaChaikaQuery.of(lub)
        assertEquals(PandaChaikaQuery("某新画师", emptyList(), null), pandaQuery)
    }
}
