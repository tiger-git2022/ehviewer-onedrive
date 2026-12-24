package com.hippo.ehviewer.client

import com.ehviewer.core.model.GalleryTag
import com.ehviewer.core.model.GalleryTagGroup
import com.ehviewer.core.model.PowerStatus
import com.ehviewer.core.model.TagNamespace
import com.ehviewer.core.model.VoteStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TitleCreatorsTest {
    @Test
    fun parsesCircleAndArtistsFromTitles() {
        assertEquals(
            TitleCreators.ParsedCreators(groups = listOf("くろほんやさん"), artists = listOf("山下クロヲ")),
            TitleCreators.parse("[くろほんやさん (山下クロヲ)] メスガキ×無知×鞭 [中国翻訳] [DL版]"),
        )
        assertEquals(
            TitleCreators.ParsedCreators(groups = listOf("くろほんやさん"), artists = listOf("山下クロヲ", "ねこ電力")),
            TitleCreators.parse("(C104) [くろほんやさん (山下クロヲ、ねこ電力)] トモダチのママ [中国翻訳]"),
        )
        assertEquals(
            TitleCreators.ParsedCreators(singles = listOf("なごやか次郎")),
            TitleCreators.parse("[迟远个人汉化] [なごやか次郎] 君は可愛い王子様 [DL版]"),
        )
        assertEquals(
            TitleCreators.ParsedCreators(groups = listOf("サークル"), artists = listOf("作者A", "作者B")),
            TitleCreators.parse("【个人汉化】 [全彩] [サークル (作者A & 作者B)] 作品名"),
        )
        assertEquals(
            TitleCreators.ParsedCreators(singles = listOf("作者名")),
            TitleCreators.parse("(同人誌) [作者名 (中国翻訳)] 作品名"),
        )
        assertEquals(
            TitleCreators.ParsedCreators(singles = listOf("松沢夢丹")),
            TitleCreators.parse("[全26P] [松沢夢丹] 乳辱エージェント"),
        )
        assertEquals(
            TitleCreators.ParsedCreators(singles = listOf("松沢夢丹")),
            TitleCreators.parse("[纯爱] [NTR] [松沢夢丹] 作品名"),
        )
        assertTrue(TitleCreators.parse("[中国翻訳] [全彩] 作品名 [DL版]").isEmpty)
        assertTrue(TitleCreators.parse("没有括号的标题 [中国翻訳]").isEmpty)
    }

    @Test
    fun matchesTagMapWithNormalizationReversalAndAliases() {
        val artists = mapOf(
            "yamashita kurowo" to "山下クロヲ",
            "matsuzawa muni" to "松沢夢丹 (旧名)",
            "mizuryu kei" to "水龍敬｜水龙敬",
            "ki-51" to "ki-51",
            "mo" to "も",
        )
        assertEquals("yamashita kurowo", TitleCreators.matchTagMap(artists, "yamashita kurowo"))
        assertEquals("yamashita kurowo", TitleCreators.matchTagMap(artists, "Yamashita  Kurowo"))
        assertEquals("yamashita kurowo", TitleCreators.matchTagMap(artists, "Kurowo Yamashita"))
        assertEquals("yamashita kurowo", TitleCreators.matchTagMap(artists, "山下クロヲ"))
        assertEquals("yamashita kurowo", TitleCreators.matchTagMap(artists, "山下 クロヲ"))
        assertEquals("matsuzawa muni", TitleCreators.matchTagMap(artists, "Muni Matsuzawa"))
        assertEquals("matsuzawa muni", TitleCreators.matchTagMap(artists, "松沢夢丹"))
        assertEquals("matsuzawa muni", TitleCreators.matchTagMap(artists, "旧名"))
        assertEquals("mizuryu kei", TitleCreators.matchTagMap(artists, "水龙敬"))
        assertEquals("mizuryu kei", TitleCreators.matchTagMap(artists, "水龍敬"))
        assertEquals("ki-51", TitleCreators.matchTagMap(artists, "ＫＩ－５１"))
        assertEquals("mo", TitleCreators.matchTagMap(artists, "も"))
        assertNull(TitleCreators.matchTagMap(artists, "不存在的作者"))
    }

    @Test
    fun detectsNonCreatorTagsInOtherNamespaces() {
        val db = mapOf(
            "a" to mapOf("matsuzawa muni" to "松沢夢丹"),
            "f" to mapOf("big breasts" to "巨乳"),
            "l" to mapOf("chinese" to "中文"),
        )
        assertTrue(TitleCreators.matchesAnyNamespace(db, TitleCreators.NON_CREATOR_NAMESPACES, "巨乳"))
        assertTrue(TitleCreators.matchesAnyNamespace(db, TitleCreators.NON_CREATOR_NAMESPACES, "中文"))
        assertFalse(TitleCreators.matchesAnyNamespace(db, TitleCreators.NON_CREATOR_NAMESPACES, "松沢夢丹"))
    }

    @Test
    fun matchesParentGalleryCreatorTags() {
        val parent = listOf(
            GalleryTagGroup(
                TagNamespace.Artist,
                listOf(
                    GalleryTag("matsuzawa muni", PowerStatus.Solid, VoteStatus.None),
                    GalleryTag("doumou", PowerStatus.Solid, VoteStatus.None),
                ),
            ),
            GalleryTagGroup(
                TagNamespace.Group,
                listOf(GalleryTag("kurohonyasan", PowerStatus.Solid, VoteStatus.None)),
            ),
        )
        val translations = mapOf(
            (TagNamespace.Artist to "matsuzawa muni") to "松沢夢丹",
            (TagNamespace.Group to "kurohonyasan") to "くろほんやさん",
        )
        assertEquals(
            TagNamespace.Artist to "matsuzawa muni",
            TitleCreators.matchParentTags(parent, "Muni Matsuzawa") { ns, tag -> translations[ns to tag] },
        )
        assertEquals(
            TagNamespace.Artist to "matsuzawa muni",
            TitleCreators.matchParentTags(parent, "松沢夢丹") { ns, tag -> translations[ns to tag] },
        )
        assertEquals(
            TagNamespace.Artist to "doumou",
            TitleCreators.matchParentTags(parent, "Doumou"),
        )
        assertEquals(
            TagNamespace.Group to "kurohonyasan",
            TitleCreators.matchParentTags(parent, "くろほんやさん") { ns, tag -> translations[ns to tag] },
        )
        assertNull(TitleCreators.matchParentTags(parent, "unknown artist"))
    }
}
