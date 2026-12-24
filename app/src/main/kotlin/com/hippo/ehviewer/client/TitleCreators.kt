package com.hippo.ehviewer.client

import com.ehviewer.core.model.GalleryTagGroup
import com.ehviewer.core.model.TagNamespace
import java.text.Normalizer

/**
 * Fork: parses creator (group/circle and artist) names from gallery titles and matches creator names against
 * [EhTagDatabase] maps or parent gallery tags. Shared by 紳士漫畫 (wnacg) tag classification and split anthology
 * chapters ([com.hippo.ehviewer.anthology.AnthologyChapters]).
 */
object TitleCreators {
    data class ParsedCreators(
        val groups: List<String> = emptyList(),
        val artists: List<String> = emptyList(),
        /** Bare `[Name]` without inner parentheses: usually an artist, sometimes a group/circle or cosplayer. */
        val singles: List<String> = emptyList(),
    ) {
        val isEmpty: Boolean get() = groups.isEmpty() && artists.isEmpty() && singles.isEmpty()
    }

    private const val MAX_LEADING_GROUPS = 4

    // Leading event/format (...) groups followed by one [...], 【...】, or ［...］ block at the start of the title
    private val LEADING_GROUP = Regex("""^\s*(?:(?:\([^)]*\)|（[^）]*）)\s*)*[\[【［]([^\]】］]+)[\]】］]""")

    // Split "[Circle (Artist)]" or "[Circle（Artist）]" into outer circle and inner artist(s)
    private val BRACKET_PARTS = Regex("""^(.*?)\s*[(（]([^)）]+)[)）]\s*$""")

    // Separators between multiple co-authors or aliases
    private val NAME_SEPARATORS = Regex("""\s*[、,，&＆/／]\s*""")
    private val ALIAS_SEPARATORS = Regex("""\s*[/／|｜]\s*""")
    private val SPACES = Regex("""\s+""")
    private val ASCII_WORD = Regex("""^[a-z0-9][a-z0-9._'-]*$""")

    // Leading bracket text that names translators, language, edition, or format rather than an artist/group
    private val NOT_CREATOR = Regex(
        """汉化|漢化|翻訳|翻译|翻譯|中文|中国|中國|日文|日语|日語|英文|英语|英語|韩漫|韓漫|chinese|english|japanese|korean|translat|個人|个人|机翻|機翻|ai翻|嵌字|重嵌|修图|修圖|修正|无修|無修|去码|去碼|步兵|骑兵|騎兵|扫图|掃圖|自购|自購|自扫|自掃|dl版|digital|全彩|彩页|彩頁|合集|合辑|合輯|单行本|單行本|同人誌|同人志|杂志|雜誌|短篇|长篇|長篇|先行版|试看|試看|高画质|高畫質|高清|校对|校對|润色|潤色|字幕|禁漫|绅士|紳士|生肉|熟肉|cg集|图集|圖集|ai图|ai圖|ai生成|3d漫画|3d漫畫|cosplay|decensored|uncensored|\braw\b""",
        RegexOption.IGNORE_CASE,
    )

    // Pure page counts, dates, chapter/volume labels, or resolution markers
    private val META_BRACKET = Regex(
        """^(?:全?\d+\s*[pP页頁話话卷册冊]?|\d{4}[.\-/]\d{1,2}(?:[.\-/]\d{1,2})?|(?:vol|ch|part|ep)\.?\s*\d+|4k|hd|1080p|前篇|后篇|後編|前編|中編|完|完結)$""",
        RegexOption.IGNORE_CASE,
    )

    // Common short content/format tags on wnacg that must not be guessed as creators when not in the title bracket
    private val COMMON_NON_CREATOR_TAGS = setOf(
        "纯爱", "純愛", "ntr", "jk", "ol", "bl", "gl", "sm", "cg", "3d", "ai", "web", "dl", "tl", "r18",
        "巨乳", "贫乳", "貧乳", "萝莉", "蘿莉", "人妻", "熟女", "御姐", "女仆", "女僕", "学生", "學生",
        "触手", "觸手", "催眠", "调教", "調教", "丝袜", "絲襪", "黑丝", "黑絲", "白丝", "白絲", "眼镜", "眼鏡",
        "双马尾", "雙馬尾", "后宫", "後宮", "伪娘", "偽娘", "扶她", "中出", "口交", "肛交", "百合", "乱伦", "亂倫",
        "痴汉", "癡漢", "强奸", "強姦", "轮奸", "輪姦", "露出", "援交", "制服", "泳装", "泳裝", "巫女", "修女",
        "精灵", "精靈", "兽耳", "獸耳", "魔物娘", "恶堕", "惡墮", "雌小鬼", "正太", "原创", "原創", "同人",
    )

    val NON_CREATOR_NAMESPACES = listOf(
        TagNamespace.Female,
        TagNamespace.Male,
        TagNamespace.Mixed,
        TagNamespace.Other,
        TagNamespace.Language,
        TagNamespace.Parody,
        TagNamespace.Character,
        TagNamespace.Location,
        TagNamespace.Reclass,
    )

    val CREATOR_NAMESPACES = listOf(
        TagNamespace.Artist,
        TagNamespace.Group,
        TagNamespace.Cosplayer,
    )

    fun normalizeSpaces(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).trim().replace(SPACES, " ").lowercase()

    fun compactKey(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).replace(SPACES, "").lowercase()

    fun isNonCreatorBracket(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        val normalized = Normalizer.normalize(trimmed, Normalizer.Form.NFKC)
        return NOT_CREATOR.containsMatchIn(normalized) || META_BRACKET.matches(normalized)
    }

    fun isNonCreatorTag(tag: String): Boolean {
        val trimmed = tag.trim()
        if (trimmed.isEmpty()) return true
        if (isNonCreatorBracket(trimmed)) return true
        return compactKey(trimmed) in COMMON_NON_CREATOR_TAGS
    }

    /**
     * Parses creator names from the first non-translator leading bracket group of [title]:
     * - `"(C104) [Circle (Artist1、Artist2)] Title"` -> `groups = ["Circle"], artists = ["Artist1", "Artist2"]`
     * - `"[Translator 汉化] [Artist] Title"` -> `singles = ["Artist"]`
     * - `"[Artist (中国翻訳)] Title"` -> `singles = ["Artist"]`
     */
    fun parse(title: String): ParsedCreators {
        var rest = title
        repeat(MAX_LEADING_GROUPS) {
            val match = LEADING_GROUP.find(rest) ?: return ParsedCreators()
            val inside = match.groupValues[1].trim()
            rest = rest.substring(match.range.last + 1)
            val parts = BRACKET_PARTS.find(inside)
            if (parts != null) {
                val outer = parts.groupValues[1].trim()
                val inner = parts.groupValues[2].trim()
                if (outer.isNotEmpty() && inner.isNotEmpty()) {
                    if (isNonCreatorBracket(outer)) return@repeat
                    if (isNonCreatorBracket(inner)) {
                        val singles = splitNames(outer)
                        if (singles.isNotEmpty()) return ParsedCreators(singles = singles)
                    } else {
                        val artists = splitNames(inner)
                        val groups = listOf(outer)
                        if (artists.isNotEmpty() || groups.isNotEmpty()) {
                            return ParsedCreators(groups = groups, artists = artists)
                        }
                    }
                    return@repeat
                }
            }
            if (isNonCreatorBracket(inside)) return@repeat
            val singles = splitNames(inside)
            if (singles.isNotEmpty()) return ParsedCreators(singles = singles)
        }
        return ParsedCreators()
    }

    private fun splitNames(raw: String): List<String> = raw
        .split(NAME_SEPARATORS)
        .map { it.trim() }
        .filter { it.isNotEmpty() && !isNonCreatorBracket(it) }
        .distinctBy(::compactKey)

    /**
     * Extracts candidate display segments from an EhTagTranslation value such as `"松沢夢丹"`,
     * `"松沢夢丹 (旧名)"`, or `"水龍敬｜水龙敬"`.
     */
    internal fun translationSegments(value: String): List<String> {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return emptyList()
        val result = ArrayList<String>(4)
        result += trimmed
        val paren = BRACKET_PARTS.find(trimmed)
        if (paren != null) {
            val outer = paren.groupValues[1].trim()
            val inner = paren.groupValues[2].trim()
            if (outer.isNotEmpty()) result += outer
            if (inner.isNotEmpty()) {
                result += inner
                inner.split(ALIAS_SEPARATORS).forEach { seg ->
                    val s = seg.trim()
                    if (s.isNotEmpty()) result += s
                }
            }
        }
        trimmed.split(ALIAS_SEPARATORS).forEach { seg ->
            val s = seg.trim()
            if (s.isNotEmpty()) result += s
        }
        return result
    }

    /**
     * Matches [name] against a single namespace map (`rawEhTag -> translation`) from [EhTagDatabase].
     * Handles exact key, NFKC/space-normalized key, reversed two-word romanized name (`"Muni Matsuzawa"` ->
     * `"matsuzawa muni"`), exact translation, space-insensitive translation, and alias segments in translations.
     */
    fun matchTagMap(tags: Map<String, String>, name: String): String? {
        val wanted = name.trim()
        if (wanted.isEmpty() || tags.isEmpty()) return null

        val lower = wanted.lowercase()
        if (lower in tags) return lower

        val norm = normalizeSpaces(wanted)
        if (norm in tags) return norm

        val underscoreAsSpace = norm.replace('_', ' ').replace(SPACES, " ").trim()
        if (underscoreAsSpace != norm && underscoreAsSpace in tags) return underscoreAsSpace

        // Reversed two-word romanized name (e.g. "Muni Matsuzawa" -> "matsuzawa muni")
        val words = underscoreAsSpace.split(' ')
        if (words.size == 2 && words.all { it.length >= 2 && ASCII_WORD.matches(it) }) {
            val reversed = "${words[1]} ${words[0]}"
            if (reversed in tags) return reversed
        }

        // Exact translation match first
        tags.entries.firstOrNull { it.value.trim().equals(wanted, ignoreCase = true) }?.key?.let { return it }

        // Space-insensitive NFKC translation match, then alias-segment match (length >= 2 for segments)
        val compactWanted = compactKey(wanted)
        if (compactWanted.isEmpty()) return null
        var aliasHit: String? = null
        for ((key, value) in tags) {
            val v = value.trim()
            if (v.isEmpty()) continue
            if (compactKey(v) == compactWanted) return key
            if (aliasHit == null && compactWanted.length >= 2 && ('(' in v || '（' in v || '/' in v || '／' in v || '|' in v || '｜' in v)) {
                val matched = translationSegments(v).any { seg ->
                    val cs = compactKey(seg)
                    cs.length >= 2 && cs == compactWanted
                }
                if (matched) aliasHit = key
            }
        }
        return aliasHit
    }

    /** Whether [name] matches a known tag in any of [namespaces] inside [tagGroups]. */
    fun matchesAnyNamespace(
        tagGroups: Map<String, Map<String, String>>,
        namespaces: Collection<TagNamespace>,
        name: String,
    ): Boolean {
        val wanted = name.trim()
        if (wanted.isEmpty()) return false
        return namespaces.any { ns ->
            val tags = ns.prefix?.let { tagGroups[it] } ?: return@any false
            matchTagMap(tags, wanted) != null
        }
    }

    /**
     * Matches [name] against the creator tags (`Artist`, `Group`, `Cosplayer`) already present on a parent gallery
     * ([parentGroups]), comparing against both the raw E-Hentai tag (including reversed two-word romanized order)
     * and its translation from [getTranslation].
     */
    fun matchParentTags(
        parentGroups: List<GalleryTagGroup>,
        name: String,
        preferredOrder: List<TagNamespace> = CREATOR_NAMESPACES,
        getTranslation: (TagNamespace, String) -> String? = { _, _ -> null },
    ): Pair<TagNamespace, String>? {
        val wanted = name.trim()
        if (wanted.isEmpty() || parentGroups.isEmpty()) return null

        val norm = normalizeSpaces(wanted)
        val underscoreAsSpace = norm.replace('_', ' ').replace(SPACES, " ").trim()
        val compactWanted = compactKey(wanted)
        val words = underscoreAsSpace.split(' ')
        val reversed = if (words.size == 2 && words.all { it.length >= 2 && ASCII_WORD.matches(it) }) {
            "${words[1]} ${words[0]}"
        } else {
            null
        }

        val groupsByNs = parentGroups.associateBy { it.namespace }
        for (ns in preferredOrder) {
            val group = groupsByNs[ns] ?: continue
            // 1. Direct match against E-Hentai raw tag text
            for (tag in group.tags) {
                val tagNorm = normalizeSpaces(tag.text)
                if (tagNorm == norm || tagNorm == underscoreAsSpace || (reversed != null && tagNorm == reversed) || compactKey(tag.text) == compactWanted) {
                    return ns to tag.text
                }
            }
            // 2. Match against translated tag text (if translation DB is available)
            for (tag in group.tags) {
                val translated = getTranslation(ns, tag.text)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                if (translated.equals(wanted, ignoreCase = true) || compactKey(translated) == compactWanted) {
                    return ns to tag.text
                }
                if (compactWanted.length >= 2 && ('(' in translated || '（' in translated || '/' in translated || '／' in translated || '|' in translated || '｜' in translated)) {
                    if (translationSegments(translated).any { seg -> compactKey(seg).let { it.length >= 2 && it == compactWanted } }) {
                        return ns to tag.text
                    }
                }
            }
        }
        return null
    }
}
