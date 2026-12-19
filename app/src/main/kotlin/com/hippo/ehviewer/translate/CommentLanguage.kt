package com.hippo.ehviewer.translate

/**
 * Fork: the language a comment is translated into, see [CommentTranslations]. [code] is stored in the settings,
 * [promptName] goes into the request to the model.
 */
enum class TargetLanguage(val code: String, val promptName: String, val displayName: String) {
    SimplifiedChinese("zh-CN", "Simplified Chinese", "简体中文"),
    TraditionalChinese("zh-TW", "Traditional Chinese", "繁體中文"),
    English("en", "English", "English"),
    Japanese("ja", "Japanese", "日本語"),
    Korean("ko", "Korean", "한국어"),
    ;

    /** The language of the comments left as they are: Chinese for both Chinese targets. */
    val primary: String
        get() = code.substringBefore('-')

    companion object {
        fun of(code: String) = entries.firstOrNull { it.code == code } ?: SimplifiedChinese
    }
}

/**
 * Fork: a first guess at the language of a comment from the scripts of its letters, before ML Kit (see
 * [CommentTranslations]). Chinese, Japanese and Korean are told apart by their scripts alone, more reliably than by
 * ML Kit on short comments; anything else (Latin, Cyrillic...) is [OTHER], for ML Kit to name.
 */
object CommentScript {
    const val CHINESE = "zh"
    const val JAPANESE = "ja"
    const val KOREAN = "ko"

    /** Letters in another script, to be named by ML Kit. */
    const val OTHER = "other"

    /** The language by script, [OTHER], or null for a comment without letters (numbers, emoji, links/emails only). */
    fun guess(text: String): String? {
        val stripped = stripNonProse(text)
        var han = 0
        var kana = 0
        var hangul = 0
        var other = 0
        var i = 0
        while (i < stripped.length) {
            val cp = stripped.codePointAt(i)
            i += Character.charCount(cp)
            when (Character.UnicodeScript.of(cp)) {
                Character.UnicodeScript.HAN -> han++
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> kana++
                Character.UnicodeScript.HANGUL -> hangul++
                else -> if (Character.isLetter(cp)) other++
            }
        }
        if (han + kana + hangul + other == 0) return null
        // A Chinese character is about a word, so is a word of about four Latin letters: "求 Kemono Friends 的汉化"
        // stays Chinese, "这本 is the best of the best" does not
        val total = han + kana + hangul + other / 4.0
        return when {
            hangul >= total * 0.3 -> KOREAN
            // Japanese writes kana around its kanji; one "の" in a Chinese comment is not enough
            kana >= 2 && kana * 4 >= han + kana && han + kana >= total * 0.3 -> JAPANESE
            han + kana >= total * 0.5 -> CHINESE
            else -> OTHER
        }
    }
}

/**
 * Fork: a comment that lists the contents of a gallery (an anthology, a magazine issue) is names and titles, nothing
 * worth translating. Told by its lines: dots leading to a page, or pages going up through the issue:
 *
 *     003 - ジョン・K・ペー太 / John K. Pe-ta ... どうしようが止まらない
 *     007 - 朱シオ / Aka Shio .............................. 不器用巫女の恋愛析願Q
 *
 * A comment of a few numbered points ("1. the art... 2. the story...") is no such list and is translated.
 */
object CommentListing {
    // "003 - ", "p.12 ", "12. ", "P45 "; not a decimal/date like "2026.11.14" or "1.5"
    private val pageRegex = Regex("""^(?:pp?\.?\s*)?(\d{1,4})\s*(?:[-–—~～:：)）|]|\.(?!\d)|\s)\s*(\S.*)$""", RegexOption.IGNORE_CASE)
    private val coverRegex = Regex("""^(?:cover|表紙|カバー)\s*[-–—:：|]+\s*\S""", RegexOption.IGNORE_CASE)

    // Dates like "2026.11.14", "2026-11-14", "11/14/2026" are never contents entries
    private val dateRegex = Regex("""^(?:\d{4}[.\-/]\d{1,2}[.\-/]\d{1,2}|\d{1,2}[.\-/]\d{1,2}[.\-/]\d{2,4})(?:\s|$)""")

    // A line whose content is just a URL ("1: https://exhentai.org/g/...") is a series link list, not a page TOC
    private val urlOnlyRegex = Regex("""^https?://\S+$""", RegexOption.IGNORE_CASE)

    // A long run of dots or the like between a name and a title, words on both sides; "そうか……" or "でも……好き" is
    // only punctuation
    private val leaderRegex = Regex("""\S\s*(?:\.{5,}|…{3,}|・{5,}|·{5,})\s*\S""")

    // A line ending in leader dots, with the title on the line below ("628 - Artist / 作者 ......\n『Title』")
    private val trailingLeaderRegex = Regex("""\S\s*(?:\.{5,}|…{3,}|・{5,}|·{5,})\s*$""")

    // The heading of the list: "Contents", "★Contents★", "目次", "収録作品:"
    private val headingRegex = Regex(
        """^[\p{P}\p{S}\s]*(?:table of contents|contents|目次|もくじ|目录|目錄|收录|收錄|収録作品|収録)[\p{P}\p{S}\s]*$""",
        RegexOption.IGNORE_CASE,
    )

    private const val MIN_ENTRIES = 4

    // Under a heading, a short list of three is enough
    private const val MIN_ENTRIES_UNDER_HEADING = 3

    private fun pageOf(line: String): Int? {
        if (dateRegex.containsMatchIn(line)) return null
        val match = pageRegex.find(line) ?: return null
        if (urlOnlyRegex.matches(match.groupValues[2].trim())) return null
        return match.groupValues[1].toInt()
    }

    /**
     * The strict test, for a whole comment: also what tells [com.hippo.ehviewer.anthology.AnthologyToc] a list of the
     * chapters to split an anthology by, so it is kept as it was. Translation uses [listingLines] besides.
     */
    fun isListing(text: String): Boolean = strictStart(text.lines()) != null

    /**
     * Where in [lines] the list of [isListing] starts: at its heading, or the first line when it has none; null when the
     * comment is no such list. What is above the heading (a remark, the title) is translated.
     */
    internal fun strictStart(lines: List<String>): Int? {
        val all = lines.withIndex().map { it.index to it.value.trim() }.filter { it.second.isNotEmpty() }
        // With a heading, the title, the cover artist and the like above it are not counted
        val heading = all.indexOfFirst { headingRegex.matches(it.second) }
        val listed = (if (heading >= 0) all.drop(heading + 1) else all).map { it.second }
        if (!isStrictList(listed, heading >= 0)) return null
        return if (heading >= 0) all[heading].first else 0
    }

    private fun isStrictList(lines: List<String>, underHeading: Boolean): Boolean {
        val minEntries = if (underHeading) MIN_ENTRIES_UNDER_HEADING else MIN_ENTRIES
        if (lines.size < minEntries) return false
        val pages = mutableListOf<Int>()
        var entries = 0
        var leaders = 0
        var logicalLines = 0
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            logicalLines++
            val page = pageOf(line)
            val isCover = page == null && coverRegex.containsMatchIn(line)
            val hasTrailingLeader = trailingLeaderRegex.containsMatchIn(line)
            val inlineLeader = !hasTrailingLeader && leaderRegex.containsMatchIn(line)
            val splitLeader = hasTrailingLeader &&
                i + 1 < lines.size && pageOf(lines[i + 1]) == null && !headingRegex.matches(lines[i + 1])
            if (page != null) pages += page
            if (inlineLeader || splitLeader) leaders++
            if (page != null || isCover || inlineLeader || splitLeader) entries++
            i += if (splitLeader) 2 else 1
        }
        // A header and credits around the list are fine, but most lines are entries
        if (entries < minEntries || entries * 2 < logicalLines) return false
        // Pages go up, allowing section resets (e.g. Color Comic at the back listed before Comic), and further than
        // the points of a comment would
        val drops = pages.zipWithNext().count { (a, b) -> b < a }
        val ordered = drops == 0 || (drops <= 2 && pages.size >= 5 && drops * 3 < pages.size)
        val paged = pages.size >= minEntries && ordered && pages.max() >= 20
        return leaders >= 3 || paged
    }

    // ---- Loose, for translation only: a list among other lines, written in more ways ----

    private val looseHeadingRegex = Regex(
        """^[\p{P}\p{S}\s]*(?:table of contents?|contents|index|chapters|chapter list|episodes|目次|もくじ|目次一覧|目录|目錄|收录|收錄|收录作品|收錄作品|作品目录|作品目錄|収録作品|収録内容|収録話|収録)[\p{P}\p{S}\s]*$""",
        RegexOption.IGNORE_CASE,
    )

    // "第3話 タイトル", "Chapter 2: Title", "Ch.4 Title", "#05 Title", "3話 タイトル"
    private val chapterRegex = Regex(
        """^(?:第\s*(\d{1,3})\s*[話话章回篇]|(?:chapter|chap\.?|ch\.?|episode|ep\.?|part|act|story|lesson|case)\s*(\d{1,3})|#\s*(\d{1,3})|(\d{1,3})\s*[話话章回])(?:\s*[-–—:：.、)）|]\s*|\s+|$)(.*)$""",
        RegexOption.IGNORE_CASE,
    )

    // "[003] Title", "【12】Title"
    private val bracketPageRegex = Regex("""^[\[［【]\s*(?:pp?\.?\s*)?(\d{1,4})\s*[\]］】]\s*(\S.*)$""", RegexOption.IGNORE_CASE)

    // The page at the end, after leaders: "タイトル／作者 …… 3", "Title ---- 12", "Title\t45", "Title    p.67"
    private val trailingLeaderPageRegex = Regex(
        """^(\S.*?)\s*(?:\.{2,}|…{2,}|・{2,}|·{2,}|-{2,}|－+|—+|―+|[~～]|\t|\u3000+| {2,})\s*(?:pp?\.?\s*)?(\d{1,4})\s*(?:p|頁|页|ページ)?$""",
        RegexOption.IGNORE_CASE,
    )

    // The page at the end, marked: "Title p.12", "Title P12"
    private val trailingMarkedPageRegex = Regex("""^(\S.*?)\s+pp?\.?\s*(\d{1,4})$""", RegexOption.IGNORE_CASE)

    // The page at the end, in parentheses: "Title (p.12)", "タイトル（12）", "Title (12-30)"
    private val parenPageRegex = Regex(
        """^(\S.*?)\s*[(（]\s*(?:pp?\.?\s*)?(\d{1,4})(?:\s*[-–~～]\s*\d{1,4})?\s*(?:p|頁|页|ページ)?\s*[)）]$""",
        RegexOption.IGNORE_CASE,
    )

    // Leaders of dashes, tabs, wide spaces too; four dots, as "..." ends many a sentence
    private val looseLeaderRegex = Regex("""\S\s*(?:\.{4,}|…{3,}|・{4,}|·{4,}|-{3,}|－{2,}|―{2,}|—{2,}|_{3,}|\t+|\u3000{2,}| {3,})\s*\S""")

    private class Entry(val page: Int?, val chapter: Int?, val leader: Boolean, val content: String)

    private fun looseEntry(line: String): Entry? {
        if (line.isEmpty() || dateRegex.containsMatchIn(line)) return null
        chapterRegex.matchEntire(line)?.let { m ->
            val n = (1..4).firstNotNullOfOrNull { m.groupValues[it].toIntOrNull() }
            return Entry(null, n, false, m.groupValues[5])
        }
        bracketPageRegex.matchEntire(line)?.let { return Entry(it.groupValues[1].toInt(), null, false, it.groupValues[2]) }
        pageRegex.find(line)?.let { m ->
            if (!urlOnlyRegex.matches(m.groupValues[2].trim())) {
                return Entry(m.groupValues[1].toInt(), null, looseLeaderRegex.containsMatchIn(line), m.groupValues[2])
            }
        }
        for (regex in listOf(trailingLeaderPageRegex, trailingMarkedPageRegex, parenPageRegex)) {
            regex.matchEntire(line)?.let { return Entry(it.groupValues[2].toInt(), null, regex === trailingLeaderPageRegex, it.groupValues[1]) }
        }
        if (looseLeaderRegex.containsMatchIn(line)) return Entry(null, null, true, line)
        return null
    }

    private fun isHeading(line: String) = headingRegex.matches(line) || looseHeadingRegex.matches(line)

    // A name, a title, a credit: no question, no sentence
    private fun looksLikeTitle(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        if ('?' in t || '？' in t || t.length > 80) return false
        return isTitleLike(t, cjkTitles = true)
    }

    private fun ordered(numbers: List<Int>): Boolean {
        val drops = numbers.zipWithNext().count { (a, b) -> b < a }
        return drops == 0 || (drops <= 2 && numbers.size >= 5 && drops * 3 < numbers.size)
    }

    // Whether the lines of a block (headings and blank lines in it) list contents
    private fun isLooseBlock(block: List<String>): Boolean {
        val heading = block.any { isHeading(it) }
        val minEntries = if (heading) 2 else 3
        val entries = ArrayList<Entry>()
        var others = 0
        var previousEntry = false
        block.forEachIndexed { i, line ->
            if (line.isEmpty() || isHeading(line)) return@forEachIndexed
            val entry = looseEntry(line)
            when {
                entry != null -> entries += entry
                // The title of the entry above, on its own line: one entry with it
                previousEntry && looksLikeTitle(line) && block.drop(i + 1).firstOrNull(String::isNotEmpty).let { it == null || looseEntry(it) != null } -> Unit
                else -> others++
            }
            previousEntry = entry != null
        }
        val n = entries.size
        if (n < minEntries || n < others) return false
        // Names and titles, not the points of a review ("1. The art is great")
        if (entries.count { looksLikeTitle(it.content) } * 10 < n * 7) return false
        if (entries.count { it.leader } >= (if (heading) 2 else 3)) return true
        val chapters = entries.mapNotNull { it.chapter }
        if (chapters.size >= minEntries && ordered(chapters)) return true
        val pages = entries.mapNotNull { it.page }
        if (pages.size < minEntries || !ordered(pages)) return false
        // Pages as in a magazine, or parts numbered 1, 2, 3 under a heading or four of them at least
        val numbered = pages.zipWithNext().all { (a, b) -> b == a + 1 } && pages.first() <= 1
        return pages.max() >= 10 || heading || (numbered && n >= 4)
    }

    /**
     * Which of [lines] list contents, wherever they are in the comment: a heading and its entries, the entries written
     * with a page at the start or at the end, a chapter number, or leaders, and the short lines between them (a section,
     * the title of the entry above). Left as they are when the rest of the comment is translated.
     */
    fun listingLines(lines: List<String>): BooleanArray {
        val trimmed = lines.map(String::trim)
        val result = BooleanArray(lines.size)
        // The strict list from its heading down, as a whole comment it was always left as it is
        strictStart(lines)?.let { start -> for (k in start until lines.size) result[k] = true }
        fun nextLine(from: Int) = (from until trimmed.size).firstOrNull { trimmed[it].isNotEmpty() }
        var i = 0
        while (i < trimmed.size) {
            val start = trimmed[i]
            if (start.isEmpty() || (!isHeading(start) && looseEntry(start) == null)) {
                i++
                continue
            }
            var end = i + 1
            var j = i + 1
            var lastWasEntry = looseEntry(start) != null
            while (j < trimmed.size) {
                val s = trimmed[j]
                if (s.isEmpty()) {
                    j++
                    continue
                }
                val entry = looseEntry(s) != null
                val keep = entry || isHeading(s) || (
                    s.length <= 60 && looksLikeTitle(s) &&
                        (lastWasEntry || nextLine(j + 1)?.let { n -> n - j <= 2 && looseEntry(trimmed[n]) != null } == true)
                    )
                if (!keep) break
                end = j + 1
                lastWasEntry = entry
                j++
            }
            if (isLooseBlock(trimmed.subList(i, end))) {
                for (k in i until end) result[k] = true
            }
            i = end
        }
        return result
    }
}

/**
 * Fork: a comment that only points somewhere, the raw (the untranslated original) or where to buy it, is links and a
 * label, nothing worth translating:
 *
 *     RAW: https://exhentai.org/g/4292915/252a0c089c/
 *     Original / buy it at DLsite: https://www.dlsite.com/maniax/work/=/product_id/RJ01234567.html
 *
 * Told by what is left once the links and the labels around them are taken out: nothing. It needs a link or the word
 * "raw", so a short remark ("Original", "Source?") is still translated, and so is a question about the link.
 */
object CommentLinks {
    // With or without "https://": "exhentai.org/g/123/abc", "www.dlsite.com/..."
    private val urlRegex = Regex(
        """(?:https?://|www\.)[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+|\b[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:com|net|org|jp|co|me|io|tv|moe|info|to|cc|gg|xyz|cn|tw|hk|kr)\b(?:/[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]*)?""",
        RegexOption.IGNORE_CASE,
    )

    private val rawWords = setOf("raw", "raws")

    // The words around such links; any other word and the comment says something
    private val labelWords = rawWords + setOf(
        "original", "originals", "orig", "source", "sauce", "src", "link", "links", "here", "mirror", "alt",
        "buy", "purchase", "support", "store", "shop", "official", "available", "at", "on", "from", "in", "of", "for",
        "and", "or", "the", "a", "it", "its", "their", "them", "by", "with", "via", "full", "page", "gallery", "work",
        "artist", "artists", "author", "circle", "version", "ver", "edition", "digital", "hd", "jp", "jpn", "japanese",
        "eng", "en", "english", "cn", "chinese", "kr", "korean", "uncensored", "uncen", "decensored", "censored",
        "color", "colored", "colour", "coloured", "dl", "download", "dlsite", "fanza", "dmm", "melonbooks", "melon",
        "toranoana", "tora", "booth", "fantia", "pixiv", "fanbox", "patreon", "twitter", "skeb", "amazon", "getchu",
        "digiket", "kindle", "previous", "prev", "next", "part", "chapter", "ch", "vol", "volume",
        "email", "mail", "contact", "discord",
    )

    // Japanese, Chinese and Korean labels, longest first: "DL版はこちら", "购买链接", "원본"
    private val cjkLabels = listOf(
        "無修正", "無修整", "同人誌", "単行本", "こちら", "ここ", "購入", "販売", "原作", "原本", "原版", "生肉", "公式", "作者",
        "作品", "リンク", "サイト", "ページ", "支援", "応援", "購買", "购买", "鏈接", "链接", "連結", "连结", "来源", "來源", "出处",
        "出處", "原图", "原圖", "邮箱", "郵箱", "원본", "구매", "링크", "여기", "版", "元", "先", "は", "で", "の", "から", "より", "在", "这里", "這裡",
    )

    fun isLinksOnly(text: String): Boolean {
        val withoutTags = htmlTagRegex.replace(text, " ")
        val hasLink = urlRegex.containsMatchIn(withoutTags) || emailRegex.containsMatchIn(withoutTags)
        var rest = urlRegex.replace(emailRegex.replace(withoutTags, " "), " ")
        // A question about the link is worth reading
        if ('?' in rest || '？' in rest) return false
        val words = rest.split(Regex("""[^\p{L}]+""")).filter(String::isNotEmpty)
        val hasRaw = words.any { it.lowercase() in rawWords } || "生肉" in rest
        if (!hasLink && !hasRaw) return false
        cjkLabels.forEach { rest = rest.replace(it, " ") }
        return rest.split(Regex("""[^\p{L}]+""")).all { it.isEmpty() || it.lowercase() in labelWords }
    }
}

/**
 * Fork: a comment that lists the other parts of a series or the other languages of a gallery is titles, links and
 * translators, nothing worth translating:
 *
 *     The series so far:
 *     00 - Sabbat - https://exhentai.org/g/1483497/3519d9a634/
 *     01 - Falling - https://exhentai.org/g/1489916/15a374622c/
 *
 *     Other Language or Version
 *     Japanese digital
 *     English digital, translated by Doujins.com
 *     Chinese digital, translated by 萌意永久润色机翻, You are here!
 *
 * Told by the format of its lines, not by the words of a heading: at least three entries of one kind, a short title with
 * a link, a title numbered 00, 01, 02 on, or a language and who translated it, in two languages or more. The other lines
 * are short headings ("Series part : 催眠用務員"), and a question among them or a longer remark and it is translated.
 */
object CommentSeries {
    private val urlRegex = Regex("""(?:https?://|www\.)\S+""", RegexOption.IGNORE_CASE)

    // "00 - Sabbat", "01. Falling", "02: Infection"
    private val numberedRegex = Regex("""^(\d{1,3})\s*[-–—.:：)）]\s*\S""")

    private val languages = setOf(
        "japanese", "english", "chinese", "korean", "spanish", "french", "german", "russian", "portuguese", "italian",
        "thai", "vietnamese", "indonesian", "polish", "ukrainian", "turkish", "arabic", "hungarian", "czech", "dutch",
        "tagalog", "filipino", "malay", "swedish", "finnish", "greek", "hebrew", "romanian", "slovak", "norwegian", "danish",
    )

    // What follows the language on such a line: "digital", "translated by X", "You are here!"
    private val versionWords = setOf(
        "digital", "print", "raw", "decensored", "uncensored", "censored", "colored", "colorized", "coloured", "rewrite",
        "rewritten", "version", "ver", "edition", "hd", "ai", "mtl", "machine", "translation", "translated", "by",
        "you", "are", "here", "and", "edited", "edit",
    )

    private val translatedByRegex = Regex("""translated\s+by""", RegexOption.IGNORE_CASE)

    private const val MIN_ENTRIES = 3
    private const val MAX_TITLE_WORDS = 10
    private const val MAX_TITLE_CHARS = 80

    // A heading or a title between the entries: "Other Language or Version", "Series part : 催眠用務員CASE.02..."
    private const val MAX_OTHER_LINE_CHARS = 60

    private fun words(text: String) = text.split(Regex("""[^\p{L}\p{N}]+""")).filter(String::isNotEmpty)

    private fun isQuestion(text: String) = '?' in text || '？' in text

    private fun isShortTitle(text: String) = !isQuestion(text) && text.trim().length <= MAX_TITLE_CHARS && words(text).size <= MAX_TITLE_WORDS

    // "00 - Sabbat - https://exhentai.org/g/1483497/3519d9a634/", "Part 2: https://..."
    private fun isLinkEntry(line: String) = urlRegex.containsMatchIn(line) && isShortTitle(urlRegex.replace(line, " "))

    // "01 - Falling": the number of a part, written with two digits or more; "1. The art is great" is a point of a review
    private fun numberOf(line: String): Int? {
        val digits = numberedRegex.find(line)?.groupValues?.get(1) ?: return null
        if (digits.length < 2 || !isShortTitle(urlRegex.replace(line, " "))) return null
        return digits.toInt()
    }

    // The language of "Japanese digital", "Chinese digital, translated by 萌意永久润色机翻, You are here!", "" for a
    // "digital" alone under it, or null for no such line
    private fun versionOf(line: String): String? {
        if (isQuestion(line)) return null
        // Who translated it is a name, whatever it is
        val words = words(line.split(translatedByRegex, limit = 2)[0]).map { it.lowercase() }
        if (words.isEmpty()) return null
        val language = words[0].takeIf { it in languages }
        val rest = if (language != null) words.drop(1) else words
        if (language == null && rest.isEmpty()) return null
        return if (rest.all { it in versionWords }) language.orEmpty() else null
    }

    fun isSeriesList(text: String): Boolean {
        val lines = text.lines().map(String::trim).filter(String::isNotEmpty)
        if (lines.size < MIN_ENTRIES) return false
        var links = 0
        val numbers = mutableListOf<Int>()
        var versions = 0
        val versionLanguages = mutableSetOf<String>()
        var others = 0
        lines.forEach { line ->
            val number = numberOf(line)
            val version = versionOf(line)
            when {
                isLinkEntry(line) || number != null -> {
                    if (isLinkEntry(line)) links++
                    if (number != null) numbers += number
                }
                version != null -> {
                    versions++
                    if (version.isNotEmpty()) versionLanguages += version
                }
                // A heading or a title between them; a question or a remark and the comment says something
                isQuestion(line) || line.length > MAX_OTHER_LINE_CHARS -> return false
                else -> others++
            }
        }
        // Parts numbered one after another: 00, 01, 02
        val numbered = numbers.size >= MIN_ENTRIES && numbers.zipWithNext().all { (a, b) -> b == a + 1 }
        val versioned = versions >= MIN_ENTRIES && versionLanguages.size >= 2
        if (links < MIN_ENTRIES && !numbered && !versioned) return false
        val entries = lines.size - others
        return entries >= others * 2
    }
}

/**
 * Fork: splits a comment into verbatim segments (already in [target], links-only lines, blank lines) and segments that
 * still need language detection / translation. Excludes target-language paragraphs (e.g. Chinese notices above an
 * English paragraph) from both detection and the translation prompt so the model only translates the foreign parts.
 */
object CommentSegments {
    data class Segment(val text: String, val translate: Boolean)

    /** [segments] of a comment, and whether a list of contents was found in it (and left as it is). */
    data class Analysis(val segments: List<Segment>, val listing: Boolean)

    private val lowerLatinWordRegex = Regex("""\b[a-z]{2,}\b""")

    private val cjkTargets = setOf(CommentScript.CHINESE, CommentScript.JAPANESE, CommentScript.KOREAN)

    /** True when [guess] already matches [target]'s script. */
    internal fun matchesTarget(guess: String, target: TargetLanguage): Boolean = when (target.primary) {
        CommentScript.JAPANESE -> guess == CommentScript.JAPANESE || guess == CommentScript.CHINESE
        CommentScript.CHINESE, CommentScript.KOREAN -> guess == target.primary
        else -> guess == CommentScript.OTHER
    }

    // A single line mixing Chinese with an actual foreign sentence ("禁止AI翻译。For one week following the timestamp...")
    // rather than short terms ("请帮忙添加Tag和修改Main Gallery Title") still needs translation
    // Only words of a sentence count ("for", "the", "you", "is"), or romanized Japanese talking: English tags ("big
    // breasts, sole female") or a romanized title among Chinese are names, kept
    private fun hasEmbeddedForeignSentence(line: String, target: TargetLanguage): Boolean {
        if (target.primary !in cjkTargets) return false
        val stripped = stripNonProse(bracketRegex.replace(line, " "))
        val words = lowerLatinWordRegex.findAll(stripped).map { it.value }.toList()
        if (words.size < 4 || words.sumOf { it.length } < 20) return false
        val sentenceWords = words.count { it in CommentWords.talk || it in CommentWords.englishFunction }
        return sentenceWords >= 2 || CommentRomaji.isRomajiSentence(stripped)
    }

    /** The language of [line] by its scripts, the titles in 『』【】[]《》 left out when there is something else. */
    internal fun guessLine(line: String): String? {
        val outside = titleBracketRegex.replace(titleBracketRegex.replace(stripNonProse(line), " "), " ")
        return CommentScript.guess(outside) ?: CommentScript.guess(line)
    }

    private fun lineInTarget(line: String, target: TargetLanguage): Boolean {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return false
        return guessLine(trimmed)?.let { matchesTarget(it, target) } == true
    }

    private fun lineNeedsTranslation(line: String, target: TargetLanguage): Boolean {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || CommentLinks.isLinksOnly(trimmed) || contactLineRegex.matches(trimmed)) return false
        val guess = guessLine(trimmed) ?: return false
        return when (target.primary) {
            CommentScript.CHINESE -> guess != CommentScript.CHINESE || hasEmbeddedForeignSentence(trimmed, target)
            CommentScript.JAPANESE -> guess != CommentScript.JAPANESE || hasEmbeddedForeignSentence(trimmed, target)
            CommentScript.KOREAN -> guess != CommentScript.KOREAN || hasEmbeddedForeignSentence(trimmed, target)
            // Latin targets (e.g. English) need ML Kit to tell English apart from Spanish/French/etc.
            else -> true
        }
    }

    /**
     * Splits [text] into alternating verbatim (`translate = false`) and translatable (`translate = true`) segments
     * whose concatenation equals [text] exactly. Blank lines between two translatable lines stay inside the same
     * translatable block so multi-paragraph foreign comments stay a single request item.
     */
    fun split(text: String, target: TargetLanguage, force: Boolean = false): List<Segment> = analyze(text, target, force).segments

    /**
     * As [split], and the same rules decide what is sent and what a reply is checked by (see [isTranslationInto]):
     *  - a list of contents in the comment ([CommentListing.listingLines]) is left as it is;
     *  - beside text in the target language or a list, a line that only names a work, a person or a group
     *    ([isTitleLike]: "Kuzure yuku risei no hate ni", "[Circle (Artist)] Title") is left as it is, the model would
     *    keep it anyway.
     * [force] (the reader asked for it) sends all that is not in the target language.
     */
    fun analyze(text: String, target: TargetLanguage, force: Boolean = false): Analysis {
        val lines = text.split('\n')
        val needs = BooleanArray(lines.size) { i -> lineNeedsTranslation(lines[i], target) }
        var listing = false
        if (!force && needs.any { it }) {
            val toc = CommentListing.listingLines(lines)
            listing = toc.any { it }
            if (target.primary in cjkTargets) {
                val besideTarget = listing || lines.indices.any { i -> !toc[i] && lineInTarget(lines[i], target) }
                for (i in lines.indices) {
                    if (needs[i] && (toc[i] || (besideTarget && isTitleLike(lines[i], cjkTitles = listing)))) needs[i] = false
                }
            } else {
                for (i in lines.indices) if (toc[i]) needs[i] = false
            }
        }
        return Analysis(segmentsOf(text, lines, needs), listing)
    }

    private fun segmentsOf(text: String, lines: List<String>, needs: BooleanArray): List<Segment> {
        if (needs.none { it }) return listOf(Segment(text, translate = false))
        // Keep blank lines bridging two translatable lines inside the same translatable segment
        val inTranslate = needs.copyOf()
        var i = 0
        while (i < lines.size) {
            if (lines[i].isBlank()) {
                var j = i
                while (j < lines.size && lines[j].isBlank()) j++
                if (i > 0 && j < lines.size && needs[i - 1] && needs[j]) {
                    for (k in i until j) inTranslate[k] = true
                }
                i = j
            } else {
                i++
            }
        }
        val result = ArrayList<Segment>()
        var start = 0
        while (start < lines.size) {
            val flag = inTranslate[start]
            var end = start + 1
            while (end < lines.size && inTranslate[end] == flag) end++
            val sb = StringBuilder()
            for (k in start until end) {
                sb.append(lines[k])
                if (k < lines.lastIndex) sb.append('\n')
            }
            // Move a trailing newline at the end of a translatable segment onto the following verbatim segment so the
            // model receives clean text without a trailing blank newline
            if (flag && end < lines.size && sb.endsWith("\n")) {
                sb.setLength(sb.length - 1)
                result += Segment(sb.toString(), translate = true)
                val nextSb = StringBuilder("\n")
                var nextEnd = end
                while (nextEnd < lines.size && !inTranslate[nextEnd]) {
                    nextSb.append(lines[nextEnd])
                    if (nextEnd < lines.lastIndex) nextSb.append('\n')
                    nextEnd++
                }
                result += Segment(nextSb.toString(), translate = false)
                start = nextEnd
            } else {
                result += Segment(sb.toString(), translate = flag)
                start = end
            }
        }
        return result
    }
}

/**
 * Fork: whether [result], the reply of the model for [source], reads as a translation into [target], by its scripts. A
 * model sometimes answers a comment instead ("Got it — noted..."), in the language of the comment; that is no
 * translation, it is neither shown nor kept. A reply as the comment was (a name) or without letters passes.
 *
 * Names and titles are kept as they were (see [CommentTranslateApi.systemPrompt]): "会有后续吗？请翻译：[Chococornet
 * (Tenro Aya)] Collapse Kuzure Yuku Risei" is Chinese, though half its letters are Latin. So what the reply took from the
 * comment as it was is left out before the scripts are counted: links, what is in brackets, capitalized words and words
 * in kana or hangul. Lower case words taken over are counted, an untranslated sentence is no translation.
 */
fun isTranslationInto(result: String, source: String, target: TargetLanguage): Boolean {
    if (result.trim() == source.trim()) {
        val stripped = stripNonProse(result).trim()
        if (CommentScript.guess(stripped) == null) return true
        val tokens = tokenRegex.findAll(stripped).map { it.value }.toList()
        // A name or two kept, but not romanized Japanese said ("Sugoi desu")
        if (tokens.size <= 3 && tokens.all { !hasCjk(it) && isNameLike(it) } && !CommentRomaji.isRomajiSentence(stripped)) return true
    }
    // Check per translatable block too: a bilingual comment whose Chinese half stayed while its English paragraph was
    // left completely untranslated must NOT pass
    val segments = CommentSegments.split(result, target)
    if (segments.any { seg ->
            if (!seg.translate) return@any false
            val check = CommentScript.guess(withoutKeptNames(seg.text, source)) ?: return@any false
            !CommentSegments.matchesTarget(check, target)
        }
    ) {
        return false
    }
    // A reply all taken over from the comment is judged as a whole: a Korean comment left as it was is no translation
    val guess = CommentScript.guess(withoutKeptNames(result, source)) ?: CommentScript.guess(result) ?: return true
    return CommentSegments.matchesTarget(guess, target)
}

// Escaped HTML tags appearing as literal text in comments, e.g. <a href="...">...</a>
private val htmlTagRegex = Regex(
    """</?(?:a|b|i|u|s|p|br|hr|img|div|span|strong|em|code|pre|font|blockquote|url|quote)(?:\s+[^>\n]*)?/?>""",
    RegexOption.IGNORE_CASE,
)

private val emailRegex = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")

// URLs (http(s)://, www., bare domains) stopping before HTML delimiters, quotes, whitespace, or CJK/fullwidth chars
// so text immediately following a link ("...</a>;;隐藏画廊") is never swallowed
private val nonProseUrlRegex = Regex(
    """(?:https?://|www\.)[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+|\b[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:com|net|org|jp|cn|tw|hk|kr|io|tv|moe|info|gg|cc|xyz|edu|gov)\b(?:/[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]*)?|\b[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,4}/[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+""",
    RegexOption.IGNORE_CASE,
)

private val atHandleRegex = Regex("""(?<![A-Za-z0-9._%+\-])@[A-Za-z0-9_.\-]{2,}""")

// Single-token contact/handle lines like "email: foo@bar.com", "discord: meganekun_tl", "twitter: @artist"
private val contactLineRegex = Regex(
    """^(?:e-?mail|mail|discord|twitter|x|pixiv|fanbox|fantia|patreon|skeb|telegram|tg|qq|wechat|wx|line|instagram|ig|bluesky|bsky|reddit|github|steam|twitch|youtube|booth|dlsite|fanza|ko-?fi|gumroad|subscribestar|afdian|ci-en|uid|handle|邮箱|郵箱)\s*[:：]\s*(\S+)$""",
    RegexOption.IGNORE_CASE,
)

/** Removes non-prose tokens (HTML tags, emails, URLs, @handles) that carry no language signal and need no translation. */
internal fun stripNonProse(text: String): String {
    var s = htmlTagRegex.replace(text, " ")
    s = emailRegex.replace(s, " ")
    s = nonProseUrlRegex.replace(s, " ")
    s = atHandleRegex.replace(s, " ")
    return s
}

// [Chococornet (Tenro Aya)], 【...】, 「...」, 『...』, (...), （...）
private val bracketRegex = Regex("""\[[^\[\]\n]*]|【[^【】\n]*】|「[^「」\n]*」|『[^『』\n]*』|\([^()\n]*\)|（[^（）\n]*）""")

// The brackets of titles only: 「」 and () hold what someone says too
private val titleBracketRegex = Regex("""\[[^\[\]\n]*]|【[^【】\n]*】|『[^『』\n]*』|《[^《》\n]*》|〈[^〈〉\n]*〉""")

/**
 * Fork: English words that tell a sentence from a name or a title. [talk] are the words of someone speaking ("please",
 * "you", "is"): a title has hardly any. [englishFunction] are the small words titles have too ("of", "the");
 * [titleFunction] adds the particles of romanized Japanese titles ("Ore no Imouto ga ...").
 */
internal object CommentWords {
    val talk = setOf(
        "i", "im", "i'm", "ive", "i've", "i'd", "i'll", "me", "my", "you", "your", "youre", "you're", "ur", "we", "our", "us",
        "they", "their", "it's", "is", "are", "was", "were", "am", "be", "been", "isnt", "isn't", "arent", "aren't",
        "wasnt", "wasn't", "do", "does", "did", "dont", "don't", "doesnt", "doesn't", "didnt", "didn't", "can", "cant",
        "can't", "could", "will", "wont", "won't", "would", "should", "must", "have", "has", "had", "please", "pls", "plz",
        "thanks", "thank", "thx", "ty", "love", "loved", "like", "liked", "want", "need", "hope", "wish", "think", "know",
        "lol", "lmao", "omg", "wtf", "not", "so", "very", "really", "too", "just", "why", "how", "what", "when", "where",
        "who", "this", "that", "these", "those", "there", "here", "if", "because", "but", "also", "still", "only", "more",
        "much", "some", "any",
    )

    val englishFunction = setOf("the", "an", "of", "in", "on", "at", "for", "with", "from", "by", "and", "or", "as", "vs", "into")

    private val titleFunction = englishFunction + setOf("a", "to", "x", "no", "ga", "wa", "wo", "ni", "de", "mo", "ka", "ne", "yo", "e")

    private val wordRegex = Regex("""\p{L}[\p{L}\p{M}'’]*""")

    /** The words in Latin letters of [text], as written. */
    fun latinWords(text: String) = wordRegex.findAll(text).map { it.value.replace('’', '\'') }
        .filter { w -> w.all { !it.isLetter() || it.code < 0x250 } }.toList()

    fun talkCount(words: List<String>) = words.count { it.lowercase() in talk }

    /** Most words, the small ones left out, capitalized: "Ore no Imouto ga Konna ni Kawaii", "Collapse". */
    fun isTitleCase(words: List<String>): Boolean {
        val content = words.filter { it.lowercase() !in titleFunction }
        if (content.isEmpty()) return false
        val capitalized = content.count { Character.isUpperCase(it.codePointAt(0)) }
        return capitalized * 10 >= content.size * 6
    }
}

/**
 * Fork: Japanese written in Latin letters. Its words cut into the syllables of romanization ("ki-mo-chi", "ku-da-sa-i");
 * English words rarely do ("the", "is", "this"). A word of talk ("desu", "kudasai", "sugoi") in lower case makes it
 * said, to be translated; without, in a comment in the target language it is as likely a title, kept as written.
 */
internal object CommentRomaji {
    private val syllables = Regex("""(?:(?:kk|ss|tt|pp|cc|tc)?(?:ch|sh|ts|[kgsztdnhbpmrwfjv])?y?[aeiouāīūēōâîûêô]+|n(?![aeiouyāīūēōâîûêô]))+""")

    private val talk = setOf(
        "desu", "desuka", "deshita", "deshou", "desho", "masu", "mashita", "masen", "kudasai", "onegai", "onegaishimasu",
        "arigatou", "arigato", "arigatō", "gozaimasu", "sugoi", "sugee", "kawaii", "kimochi", "kimochii", "yamete", "yamero",
        "yabai", "daisuki", "ikuzo", "hayaku", "nani", "naruhodo", "ureshii", "kakkoii", "saikou", "saiko", "saikō", "oishii",
        "hontou", "honto", "hontō", "totemo", "motto", "ganbatte", "gambatte", "omedetou", "maji", "doushite", "iku", "ii",
        "dame", "sou",
    )

    private fun isSyllabic(word: String) = syllables.matches(word.lowercase())

    private fun words(text: String) = CommentWords.latinWords(stripNonProse(text)).filter { w -> w.none(Char::isDigit) }

    /** Two words or more, nearly all syllables of romanization, no English small word among them. */
    fun isRomaji(text: String): Boolean {
        val words = words(text)
        if (words.size < 2) return false
        val lower = words.map { it.lowercase() }
        if (lower.any { it in CommentWords.talk || it in CommentWords.englishFunction }) return false
        val syllabic = words.count(::isSyllabic)
        return syllabic * 100 >= words.size * 85 && words.any { it.length >= 4 && isSyllabic(it) }
    }

    /** Romanized Japanese someone says ("kimochi ii", "Sugoi desu ne", "yamete!"), not a title in capitals. */
    fun isRomajiSentence(text: String): Boolean {
        val words = words(text)
        if (words.isEmpty()) return false
        // "ii" in lower case: "II" is a number
        if (words.none { it.lowercase() in talk && (it != "II" && it != "Ii") }) return false
        if (words.size >= 2 && CommentWords.isTitleCase(words)) return false
        return words.count(::isSyllabic) * 10 >= words.size * 6
    }
}

/**
 * Fork: whether [line] only names a work, a person or a group: in brackets, or a few words in title case ("Collapse
 * Kuzure Yuku Risei"), or romanized Japanese without a word of talk ("kuzure yuku risei no hate ni"). Beside text in
 * the target language it is kept as written, as the model is asked to (see [CommentTranslateApi.systemPrompt]).
 * [cjkTitles]: in a list of contents, a short line in Chinese or Japanese without a sentence's punctuation too.
 */
internal fun isTitleLike(line: String, cjkTitles: Boolean = false): Boolean {
    val stripped = stripNonProse(line).trim()
    if (stripped.isEmpty() || '?' in stripped || '？' in stripped) return false
    var text = stripped
    repeat(2) { text = bracketRegex.replace(text, " ") }
    // All in brackets
    if (text.none(Char::isLetter)) return stripped.any(Char::isLetter) && text.length < stripped.length
    // "！" and "♥" are in many a title, "。" ends a sentence
    if (hasCjk(text)) return cjkTitles && stripped.length <= 60 && '。' !in stripped
    val words = CommentWords.latinWords(text)
    if (words.isEmpty() || words.size > 12) return false
    if (CommentRomaji.isRomajiSentence(text)) return false
    val talk = CommentWords.talkCount(words)
    val titleCase = CommentWords.isTitleCase(words) && (talk == 0 || (talk == 1 && words.size >= 3))
    return titleCase || (talk == 0 && CommentRomaji.isRomaji(text))
}

// Letters, digits, and underscores (for kept handles like meganekun_tl); Chinese runs to the next space or punctuation
private val tokenRegex = Regex("""[\p{L}\p{N}\p{M}'’_]+""")

/** [result] without what it kept as it was in [source]: links, emails, contact handles, brackets, names and titles. */
internal fun withoutKeptNames(result: String, source: String): String {
    val sourceLower = source.lowercase()
    val sourceWords = tokenRegex.findAll(sourceLower).map { it.value }.toSet()
    val withoutContactLines = result.lines().joinToString("\n") { line ->
        val trimmed = line.trim()
        val match = contactLineRegex.matchEntire(trimmed)
        if (match != null && match.groupValues[1].lowercase() in sourceLower) " " else line
    }
    var text = stripNonProse(withoutContactLines)
    // Brackets twice: a name in brackets in a title in brackets
    repeat(2) {
        text = bracketRegex.replace(text) { match ->
            val inside = match.value.substring(1, match.value.length - 1).trim()
            if (inside.isNotEmpty() && inside.lowercase() in sourceLower) " " else match.value
        }
    }
    return tokenRegex.replace(text) { match ->
        val token = match.value
        val kept = if (hasCjk(token)) token.lowercase() in sourceLower else token.lowercase() in sourceWords
        if (kept && isNameLike(token)) " " else token
    }
}

// Chinese and Japanese run on without spaces: a title kept is part of a longer run in the comment
private fun hasCjk(token: String) = token.codePoints().anyMatch {
    when (Character.UnicodeScript.of(it)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.HANGUL -> true
        else -> false
    }
}

// "Sabbat", "CASE", "02", "meganekun_tl", "杉崎霧香の一週間", "Doujins": a name, title, or handle, not a prose word ("please")
private fun isNameLike(token: String): Boolean {
    val first = token.codePointAt(0)
    if (Character.isUpperCase(first) || Character.isDigit(first)) return true
    if ('_' in token || token.any { it.isDigit() }) return true
    var i = 0
    while (i < token.length) {
        val cp = token.codePointAt(i)
        i += Character.charCount(cp)
        when (Character.UnicodeScript.of(cp)) {
            Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> return true
            else -> Unit
        }
    }
    return false
}
