package com.hippo.ehviewer.translate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommentTranslateTest {
    @Test
    fun scriptGuess() {
        assertEquals(CommentScript.CHINESE, CommentScript.guess("翻译组辛苦了，嵌字很用心 👍"))
        assertEquals(CommentScript.CHINESE, CommentScript.guess("求 Kemono Friends 的汉化"))
        assertEquals(CommentScript.CHINESE, CommentScript.guess("我の老婆"))
        assertEquals(CommentScript.CHINESE, CommentScript.guess("翻譯組辛苦了"))
        assertEquals(CommentScript.JAPANESE, CommentScript.guess("やっと来た、2話目の展開が神すぎる"))
        assertEquals(CommentScript.KOREAN, CommentScript.guess("한글판도 올렸습니다. 항상 응원해 주셔서 감사합니다!"))
        assertEquals(CommentScript.KOREAN, CommentScript.guess("ㅋㅋㅋㅋ"))
        assertEquals(CommentScript.OTHER, CommentScript.guess("Thought it was Kronii from the thumbnail"))
        assertEquals(CommentScript.OTHER, CommentScript.guess("这本 is the best of the best"))
        assertEquals(CommentScript.CHINESE, CommentScript.guess("汉化版在这里 https://e-hentai.org/g/123/abcdef/"))
        assertNull(CommentScript.guess("https://e-hentai.org/g/123/abcdef/"))
        assertNull(CommentScript.guess("lianjia3366@gmail.com"))
        assertEquals(
            CommentScript.CHINESE,
            CommentScript.guess("""<a href="https://exhentai.org/?f_search=Chinese&incest%3realporn%24&advsearch=1&f_sh=on">https://exhentai.org/?f_search=Chinese&incest%3realporn%24&advsearch=1&f_sh=on</a>;;隐藏画廊链接咋用？我点不开呢"""),
        )
        assertNull(CommentScript.guess("+1 👍 2333"))
    }

    @Test
    fun listing() {
        val contents = """
            COMIC Masyo 2026-02
            コミックマショウ 2026年2月号

            ILLUSTRATION Urushihara Satoshi / うるし原智志

            ★Contents★
            003 - ジョン・K・ペー太 / John K. Pe-ta ... どうしようが止まらない
            007 - 朱シオ / Aka Shio .............................. 不器用巫女の恋愛析願Q
            029 - 戸村水仙 / Tomura Suisen ................. ダメギャルと恋の授業
            107 - ジロウ / Jirou ..................................... 熟女好きな俺の新しい扉
            131 - あ~る・こが / R-Koga ....................... 双子ミニマム母娘
            239 - ジョン・K・ペー太 / John K. Pe-ta ... 歴戦の女戦士と僕の旅 10話 chapter 10!
        """.trimIndent()
        assertTrue(CommentListing.isListing(contents))
        // Pages alone, without dots
        assertTrue(CommentListing.isListing("Contents\n001 Foo / Bar\n021 Baz / Qux\n045 Quux\n069 Corge\n091 Grault"))
        // Pages and authors under a heading, after the titles and the cover artist
        val anthology = """
            Sanran Anthology Comics Vol. 3
            産卵 アンソロジーコミックス Vol.3 デジタル版 [中文翻译]

            Cover artist - Matsunami Rumi

            Contents
            005 - Matsunami Rumi
            025 - Aya Hinase
            045 - kinntarou
        """.trimIndent()
        assertTrue(CommentListing.isListing(anthology))
        // Three points without a heading are not a list of contents
        assertFalse(CommentListing.isListing("Title\n5 - good\n25 - meh\n45 - bad"))
        // Dots alone, without pages
        assertTrue(CommentListing.isListing("Contents\nAka Shio ........ 不器用巫女\nTomura ........ ダメギャル\nJirou ........ 熟女好き\nR-Koga ……… 双子"))
        // Points of a review are translated
        assertFalse(CommentListing.isListing("Thoughts:\n1. The art is great\n2. The story drags\n3. Too short\n4. Still worth it"))
        // Ellipses of a Japanese comment are punctuation, not leaders
        assertFalse(CommentListing.isListing("そうか……\nでも……\nうーん……\nまあ……好きだけど……"))
        assertFalse(CommentListing.isListing("한글판도 올렸습니다.\n항상 응원해 주셔서 감사합니다!"))
        assertFalse(CommentListing.isListing("Page 12 is the best...\nAnd 30 too\nLove it\nThanks for uploading\nMore please"))
        // Link list + date at the bottom is not a magazine TOC
        assertFalse(
            CommentListing.isListing(
                "图源：https://exhentai.org/g/1/a/\n1：https://exhentai.org/g/2/b/\n2：https://exhentai.org/g/3/c/\n3：https://exhentai.org/g/4/d/\n4：本书\n2026.11.14",
            ),
        )
        // Two-line magazine TOC with Color Comic pages before Comic pages
        assertTrue(
            CommentListing.isListing(
                """
                Cover - Shiokonbu / しおこんぶ
                Color Comic
                628 - Tamazatou / 玉砂糖 ......................
                『ふしぎカノジョラブ契約中 第3話』
                641 - Chiri / ちり ............................
                『僕と彼女の搾精性活8』
                Comic
                003 - Tohyama Eight / 東山エイト ..............
                『キミは俺の本指名(推し)！ 1話』
                040 - Takota Konu / 蛸田こぬ ..................
                『年上彼女の落とし方。2』
                063 - Cucchiore / くっきおーれ ................
                『エール』
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun linksOnly() {
        assertTrue(CommentLinks.isLinksOnly("RAW: https://exhentai.org/g/4292915/252a0c089c/"))
        assertTrue(CommentLinks.isLinksOnly("raw\nexhentai.org/g/4292915/252a0c089c"))
        assertTrue(CommentLinks.isLinksOnly("Raw"))
        assertTrue(CommentLinks.isLinksOnly("Raw: https://e-hentai.org/g/1/a/\nBuy the original at DLsite: https://www.dlsite.com/maniax/work/=/product_id/RJ01234567.html"))
        assertTrue(CommentLinks.isLinksOnly("Support the artist: https://www.melonbooks.co.jp/detail/detail.php?product_id=123"))
        assertTrue(CommentLinks.isLinksOnly("原作 / Raw: https://e-hentai.org/g/1/a/\nDL版はこちら https://www.dmm.co.jp/dc/doujin/-/detail/=/cid=d_123/"))
        assertTrue(CommentLinks.isLinksOnly("Japanese raw (uncensored) - https://e-hentai.org/g/1/a/"))
        // Something said besides the links
        assertFalse(CommentLinks.isLinksOnly("Thanks for the translation! Raw: https://e-hentai.org/g/1/a/"))
        assertFalse(CommentLinks.isLinksOnly("The raw is uncensored, why is this one censored https://e-hentai.org/g/1/a/"))
        assertFalse(CommentLinks.isLinksOnly("Is this the original? https://e-hentai.org/g/1/a/"))
        assertFalse(CommentLinks.isLinksOnly("この作品の原作はこちら、続編も出てほしい https://e-hentai.org/g/1/a/"))
        // No link and no "raw": a short remark, translated
        assertFalse(CommentLinks.isLinksOnly("Original"))
        assertFalse(CommentLinks.isLinksOnly("Source?"))
        assertFalse(CommentLinks.isLinksOnly("Drawn so well"))
    }

    @Test
    fun endpoint() {
        assertEquals("https://api.deepseek.com/v1/chat/completions", TranslateConfig("https://api.deepseek.com/v1/", "", "m").endpoint)
        assertEquals("https://x.com/v1/chat/completions", TranslateConfig("https://x.com/v1/chat/completions", "", "m").endpoint)
        assertEquals("https://x.com/v1/models", TranslateConfig("https://x.com/v1/chat/completions", "", "").modelsEndpoint)
        assertEquals("https://api.deepseek.com/v1/models", TranslateConfig("https://api.deepseek.com/v1/", "", "").modelsEndpoint)
    }

    @Test
    fun parseModels() {
        val body = """{"object":"list","data":[{"id":"deepseek-reasoner","object":"model"},{"id":"deepseek-chat","object":"model"}]}"""
        assertEquals(listOf("deepseek-chat", "deepseek-reasoner"), CommentTranslateApi.parseModels(body))
        assertEquals(listOf("a", "b"), CommentTranslateApi.parseModels("""{"models":[{"name":"b"},{"name":"a"}]}"""))
        assertNull(CommentTranslateApi.parseModels("""{"data":[]}"""))
        assertNull(CommentTranslateApi.parseModels("<html>"))
    }

    @Test
    fun parseTranslations() {
        val content = "<think>hmm</think>\n```json\n[{\"id\":1,\"text\":\"你好\"},{\"id\":\"2\",\"text\":\"再见\"}]\n```"
        assertEquals(mapOf(1 to "你好", 2 to "再见"), CommentTranslateApi.parseTranslations(content))
        assertNull(CommentTranslateApi.parseTranslations("你好"))
        assertEquals("你好", CommentTranslateApi.cleanContent("```\n你好\n```"))
    }

    @Test
    fun replyAndError() {
        val reply = """{"choices":[{"index":0,"message":{"role":"assistant","content":"[{\"id\":1,\"text\":\"好\"}]"}}]}"""
        assertEquals("""[{"id":1,"text":"好"}]""", CommentTranslateApi.replyContent(reply))
        assertEquals("Invalid API key", CommentTranslateApi.errorMessage("""{"error":{"message":"Invalid API key","type":"auth"}}"""))
        assertEquals("bad", CommentTranslateApi.errorMessage("""{"error":"bad"}"""))
        assertNull(CommentTranslateApi.errorMessage("<html>"))
    }

    @Test
    fun streamedReply() {
        // As the relays send it: the thoughts in reasoning_content, the answer in content, then [DONE]
        val body = """
            data: {"choices":[{"delta":{"role":"assistant"},"index":0}]}

            data: {"choices":[{"delta":{"reasoning_content":"We need"},"index":0}]}

            data: {"choices":[{"delta":{"content":"早上"},"index":0}]}

            data: {"choices":[{"delta":{"content":"好"},"index":0}]}

            data: [DONE]
        """.trimIndent()
        assertEquals("早上好", CommentTranslateApi.replyContent(body))
        assertNull(CommentTranslateApi.replyContent("data: [DONE]"))
    }

    @Test
    fun thinking() {
        val short = listOf(CommentTranslateApi.Item(1, "Thanks!"))
        val long = listOf(CommentTranslateApi.Item(1, "a".repeat(CommentTranslateApi.DEFAULT_SHORT_REQUEST_CHARS + 1)))
        assertTrue(CommentTranslateApi.thinkingOff(ThinkingMode.AUTO, short))
        assertFalse(CommentTranslateApi.thinkingOff(ThinkingMode.AUTO, long))
        // The limit as set: higher, the long request goes without thinking; 0, even a short one thinks
        assertTrue(CommentTranslateApi.thinkingOff(ThinkingMode.AUTO, long, shortRequestChars = 1000))
        assertFalse(CommentTranslateApi.thinkingOff(ThinkingMode.AUTO, short, shortRequestChars = 0))
        assertFalse(CommentTranslateApi.thinkingOff(ThinkingMode.ON, short))
        assertTrue(CommentTranslateApi.thinkingOff(ThinkingMode.OFF, long))
        assertEquals(ThinkingMode.AUTO, ThinkingMode.of("?"))

        val config = TranslateConfig("http://x/v1", "", "m", stream = true)
        val off = CommentTranslateApi.requestBody(config, "s", "u", noThinking = true).toString()
        assertTrue("\"thinking\":{\"type\":\"disabled\"}" in off)
        assertTrue("\"reasoning_effort\":\"none\"" in off)
        assertTrue("\"stream\":true" in off)
        assertFalse("thinking" in CommentTranslateApi.requestBody(config, "s", "u", noThinking = false).toString())
    }

    @Test
    fun partialTranslations() {
        val content = """[{"id":1,"text":"第一条\n完了"},{"id": 2, "text": "第二条说到一半\"引"""
        assertEquals(mapOf(1 to "第一条\n完了", 2 to "第二条说到一半\"引"), CommentTranslateApi.partialTranslations(content))
        assertEquals(mapOf(1 to "好"), CommentTranslateApi.partialTranslations("""[{"id":"1","text":"好\u"""))
        assertEquals(emptyMap(), CommentTranslateApi.partialTranslations("""<think>[{"id":1,"text":"x"""))
        assertEquals(mapOf(1 to "y"), CommentTranslateApi.partialTranslations("""<think>hm</think>[{"id":1,"text":"y"""))
        assertEquals(emptyMap(), CommentTranslateApi.partialTranslations("""[{"id":1,"text":"""))
        // The text before the id, as JSON allows
        assertEquals(
            mapOf(1 to "一 }", 2 to "二"),
            CommentTranslateApi.partialTranslations("""[{"text":"一 }","id":1},{"text":"二","id":"2"},{"text":"三还没有 id"""),
        )
    }

    @Test
    fun translationCheck() {
        val zh = TargetLanguage.SimplifiedChinese
        val source = "Page 9 was water damaged, work with what is legible."
        // The model answered the comment instead of translating it
        assertFalse(isTranslationInto("Got it — noted. I'll work with what's legible.", source, zh))
        assertTrue(isTranslationInto("第 9 页被水泡坏了，按能看清的来。", source, zh))
        assertTrue(isTranslationInto("Kronii 太可爱了", "Kronii is so cute", zh))
        assertTrue(isTranslationInto("Kronii", "Kronii", zh))
        assertTrue(isTranslationInto("+1 👍", "+1 👍 lol", zh))
        assertFalse(isTranslationInto("한글판도 올렸습니다", "한글판도 올렸습니다!", zh))
        assertTrue(isTranslationInto("I uploaded the Korean version too", "한글판도 올렸습니다", TargetLanguage.English))
        assertFalse(isTranslationInto("我也上传了韩文版", "한글판도 올렸습니다", TargetLanguage.English))
        assertTrue(isTranslationInto("最高", "The best", TargetLanguage.Japanese))
        assertFalse(isTranslationInto("The best!", "The best", TargetLanguage.Japanese))
        // Names and titles kept as they were
        assertTrue(
            isTranslationInto(
                "会有后续部分吗？\n\n请翻译：\n[Chococornet (Tenro Aya)] Collapse Kuzure Yuku Risei [Digital]\n\n????????????",
                "Will there be part?\n\nplease translate:\n[Chococornet (Tenro Aya)] Collapse Kuzure Yuku Risei [Digital]\n\n????????????",
                zh,
            ),
        )
        assertTrue(
            isTranslationInto(
                "目前的系列：\n00 - Sabbat - https://exhentai.org/g/1483497/3519d9a634/\n01 - Falling - https://exhentai.org/g/1489916/15a374622c/\n02 - Infection - https://exhentai.org/g/1498637/654f6cd1f3/",
                "The series so far:\n00 - Sabbat - https://exhentai.org/g/1483497/3519d9a634/\n01 - Falling - https://exhentai.org/g/1489916/15a374622c/\n02 - Infection - https://exhentai.org/g/1498637/654f6cd1f3/",
                zh,
            ),
        )
        assertTrue(isTranslationInto("这是催眠用務員CASE.02杉崎霧香の一週間的续作吗", "Is this the sequel to 催眠用務員CASE.02杉崎霧香の一週間?", zh))
        // An untranslated sentence, lower case words and all, is still no translation
        assertFalse(isTranslationInto("会有后续吗？please translate the next one too, it is so good", "Will there be more? please translate the next one too, it is so good", zh))
        // Capitalized words not in the comment count
        assertFalse(isTranslationInto("Got It, Noted. I Will Do That", "Page 9 was water damaged", zh))
        // An untranslated English sentence returned verbatim must fail
        val enNotice = "For one week following the timestamp of this file's upload to E-Hentai, it is strictly prohibited to use it for any AI-based processes."
        assertFalse(isTranslationInto(enNotice, enNotice, zh))
        // A bilingual Chinese+English comment whose English paragraph was left untranslated must also fail
        val bilingual = """
            Raw: https://www.dmm.co.jp/dc/doujin/-/detail/=/cid=d_833544/
            请帮忙添加Tag和修改Main Gallery Title

            此档在上传到e站时间戳开始的一周内禁止用于任何未经人工改正的AI嵌字，AI翻译，AI涂色等行为并再次上传到e站，违者全家得胰腺癌暴毙！！！

            $enNotice
        """.trimIndent()
        assertFalse(isTranslationInto(bilingual, bilingual, zh))
    }

    @Test
    fun segmentsExcludeTargetLanguageLines() {
        val zh = TargetLanguage.SimplifiedChinese
        val enPara = "For one week following the timestamp of this file's upload to E-Hentai, it is strictly prohibited to use it for any AI-based processes."
        val bilingual = """
            Raw: https://www.dmm.co.jp/dc/doujin/-/detail/=/cid=d_833544/
            请帮忙添加Tag和修改Main Gallery Title

            此档在上传到e站时间戳开始的一周内禁止用于任何未经人工改正的AI嵌字，AI翻译，AI涂色等行为并再次上传到e站，违者全家得胰腺癌暴毙！！！

            $enPara
        """.trimIndent()
        val segments = CommentSegments.split(bilingual, zh)
        assertEquals(bilingual, segments.joinToString("") { it.text })
        val toTranslate = segments.filter { it.translate }
        assertEquals(1, toTranslate.size)
        assertEquals(enPara, toTranslate[0].text)
        // Pure Chinese with English terms needs no translation
        val pureZh = "Raw: https://www.dmm.co.jp/dc/doujin/-/detail/=/cid=d_833544/\n请帮忙添加Tag和修改Main Gallery Title"
        assertTrue(CommentSegments.split(pureZh, zh).none { it.translate })
        // Pure multi-paragraph English stays a single translatable segment
        val multiEn = "First paragraph in English.\n\nSecond paragraph in English."
        val enSegments = CommentSegments.split(multiEn, zh)
        assertEquals(1, enSegments.size)
        assertTrue(enSegments[0].translate)
        assertEquals(multiEn, enSegments[0].text)
        // Chinese commission notice containing a standalone email line needs no translation
        val zhWithEmail = """
            [廉价汉化组]
            汉化委托联系QQ及邮箱:
            3683304313
            lianjia3366@gmail.com
            非诚勿扰、感谢支持。
        """.trimIndent()
        assertTrue(CommentSegments.split(zhWithEmail, zh).none { it.translate })
        // Escaped HTML link attached directly to Chinese text needs no translation
        val zhWithHtmlLink = """<a href="https://exhentai.org/?f_search=Chinese&incest%3realporn%24&advsearch=1&f_sh=on">https://exhentai.org/?f_search=Chinese&incest%3realporn%24&advsearch=1&f_sh=on</a>;;隐藏画廊链接咋用？我点不开呢"""
        assertTrue(CommentSegments.split(zhWithHtmlLink, zh).none { it.translate })
        // English commission comment with RAW link, email and discord handle translates only the English prose
        val enCommission = """
            Japanese (RAW): https://exhentai.org/g/3909596/f9d0d24158/

            Commissioned by: Anonymous
            If you'd like to commission a translation, contact me via any of the methods below:
            email: meganekun_tl@outlook.com
            discord: meganekun_tl
        """.trimIndent()
        val commissionSegments = CommentSegments.split(enCommission, zh)
        assertEquals(enCommission, commissionSegments.joinToString("") { it.text })
        val commissionToTranslate = commissionSegments.filter { it.translate }
        assertEquals(1, commissionToTranslate.size)
        assertEquals(
            "Commissioned by: Anonymous\nIf you'd like to commission a translation, contact me via any of the methods below:",
            commissionToTranslate[0].text,
        )
        // Translated reply keeping RAW link, email and discord handle must pass isTranslationInto (both verbatim and translated labels)
        val commissionReplyKeptLabels = """
            Japanese (RAW): https://exhentai.org/g/3909596/f9d0d24158/

            委托方：匿名
            如果你想委托翻译，请通过以下任意方式联系我：
            email: meganekun_tl@outlook.com
            discord: meganekun_tl
        """.trimIndent()
        assertTrue(isTranslationInto(commissionReplyKeptLabels, enCommission, zh))
        val commissionReplyTranslatedLabels = """
            生肉：https://exhentai.org/g/3909596/f9d0d24158/

            委托方：匿名
            如果你想委托翻译，请通过以下任意方式联系我：
            邮箱：meganekun_tl@outlook.com
            Discord：meganekun_tl
        """.trimIndent()
        assertTrue(isTranslationInto(commissionReplyTranslatedLabels, enCommission, zh))
        // Untranslated commission comment must still fail isTranslationInto
        assertFalse(isTranslationInto(enCommission, enCommission, zh))
        // Repeated short English phrase must be selected for translation and rejected if echoed unchanged
        val repeated = "wake up wake up wake up"
        assertTrue(CommentSegments.split(repeated, zh).any { it.translate })
        assertFalse(isTranslationInto(repeated, repeated, zh))
        assertTrue(isTranslationInto("醒醒 醒醒 醒醒", repeated, zh))
        assertTrue("MUST translate every text" in CommentTranslateApi.systemPrompt(zh, strictRetry = true))
    }

    @Test
    fun seriesList() {
        val series = """
            The series so far:
            00 - Sabbat - https://exhentai.org/g/1483497/3519d9a634/
            01 - Falling - https://exhentai.org/g/1489916/15a374622c/
            02 - Infection - https://exhentai.org/g/1498637/654f6cd1f3/
            06 - Collapse - (JP) https://exhentai.org/g/2572161/f7c3e7e9ca/
            08 - Undermine - https://exhentai.org/g/2992104/a81bd06755/
        """.trimIndent()
        assertTrue(CommentSeries.isSeriesList(series))
        val versions = """
            Other Language or Version
            Japanese digital
            Korean digital
            English digital, translated by Doujins.com
            Chinese digital, translated by 萌意永久润色机翻, You are here!

            Series part : 催眠用務員
            Japanese digital
            Korean digital, translated by Team Edge
            Chinese digital, translated by 高端※心海汉化组
            digital

            Series part : 催眠用務員CASE.02杉崎霧香の一週間
            Japanese digital
            Korean digital, translated by Team Edge
        """.trimIndent()
        assertTrue(CommentSeries.isSeriesList(versions))
        // A question about the series, or a remark with links, is translated
        assertFalse(CommentSeries.isSeriesList("Is there a part 4?\nThe series so far:\nI loved the first two, the third not so much\nWhen is the next one coming out"))
        assertFalse(CommentSeries.isSeriesList("这是 https://exhentai.org/g/2572161/f7c3e7e9ca/ 这个之后的下一章吗？"))
        assertFalse(CommentSeries.isSeriesList("Will there be part?\n\nplease translate:\n[Chococornet (Tenro Aya)] Collapse Kuzure Yuku Risei [Digital]"))
        assertFalse(CommentSeries.isSeriesList("Thanks for the translation!\nThe art is great\nPlease do the next part https://exhentai.org/g/1/a/"))
        assertFalse(CommentSeries.isSeriesList("Next: I hope they do the sequel\nEnglish please\nThe Japanese version is better"))
        // Parts numbered without links
        assertTrue(CommentSeries.isSeriesList("01 - Sabbat\n02 - Falling\n03 - Infection\n04 - Awakening"))
        // The words of a heading are not enough, the entries are what count
        assertFalse(CommentSeries.isSeriesList("The series so far:\n00 - Sabbat - https://exhentai.org/g/1/a/\nSo good, can't wait for more"))
        assertFalse(CommentSeries.isSeriesList("Other Language or Version\nJapanese digital\nI liked the Japanese one more, the translation here is off"))
        // Points of a review, numbered but no parts
        assertFalse(CommentSeries.isSeriesList("Thoughts:\n1. The art is great\n2. The story drags\n3. Too short\n4. Still worth it"))
        // One language only is no list of versions
        assertFalse(CommentSeries.isSeriesList("English\nEnglish\nEnglish please"))
    }

    @Test
    fun romaji() {
        assertTrue(CommentRomaji.isRomaji("kuzure yuku risei no hate ni"))
        assertTrue(CommentRomaji.isRomaji("Ore no Imouto ga Konna ni Kawaii Wake ga Nai"))
        assertFalse(CommentRomaji.isRomaji("Thought it was Kronii from the thumbnail"))
        assertFalse(CommentRomaji.isRomaji("made in heaven"))
        assertFalse(CommentRomaji.isRomaji("wake up wake up wake up"))
        // Said, not a title
        assertTrue(CommentRomaji.isRomajiSentence("kimochi ii"))
        assertTrue(CommentRomaji.isRomajiSentence("Sugoi desu ne"))
        assertTrue(CommentRomaji.isRomajiSentence("yamete kudasai!!"))
        assertTrue(CommentRomaji.isRomajiSentence("Kimochi"))
        assertFalse(CommentRomaji.isRomajiSentence("Ore no Imouto ga Konna ni Kawaii Wake ga Nai"))
        assertFalse(CommentRomaji.isRomajiSentence("kuzure yuku risei no hate ni"))
        assertFalse(CommentRomaji.isRomajiSentence("Part II"))
    }

    @Test
    fun titleLike() {
        assertTrue(isTitleLike("Kuzure yuku risei no hate ni"))
        assertTrue(isTitleLike("[Chococornet (Tenro Aya)] Collapse Kuzure Yuku Risei [Digital]"))
        assertTrue(isTitleLike("Ore no Imouto ga Konna ni Kawaii Wake ga Nai"))
        assertTrue(isTitleLike("Kronii"))
        assertFalse(isTitleLike("Kronii is so cute"))
        assertFalse(isTitleLike("wake up wake up wake up"))
        assertFalse(isTitleLike("kimochi ii"))
        assertFalse(isTitleLike("Will there be part?"))
        assertFalse(isTitleLike("Thanks"))
        // Chinese or Japanese only as a title in a list of contents
        assertFalse(isTitleLike("はじめての夜"))
        assertTrue(isTitleLike("はじめての夜", cjkTitles = true))
        assertTrue(isTitleLike("キミは俺の本指名(推し)！ 1話", cjkTitles = true))
        assertFalse(isTitleLike("続きが読みたいです。", cjkTitles = true))
    }

    @Test
    fun mostlyChineseNotSent() {
        val zh = TargetLanguage.SimplifiedChinese
        // A romanized title among Chinese is kept: neither sent nor checked as untranslated
        val withTitle = "感谢汉化！\nKuzure yuku risei no hate ni\n期待续作"
        assertTrue(CommentSegments.split(withTitle, zh).none { it.translate })
        assertTrue(isTranslationInto(withTitle, withTitle, zh))
        val withGalleryTitle = "求汉化这本\n[Chococornet (Tenro Aya)] Collapse Kuzure Yuku Risei [Digital]"
        assertTrue(CommentSegments.split(withGalleryTitle, zh).none { it.translate })
        // English tags in a Chinese line are terms, not a sentence
        assertTrue(CommentSegments.split("这本的标签建议加上 big breasts, sole female, nakadashi", zh).none { it.translate })
        // A Japanese title in 『』 in a Chinese line
        assertTrue(CommentSegments.split("求『となりのお姉さんがエッチすぎる』的汉化", zh).none { it.translate })
        // A sentence among Chinese is still sent
        val withSentence = "感谢汉化！\nThe second story is the best one in the book, thanks for the upload"
        assertEquals(listOf("The second story is the best one in the book, thanks for the upload"), CommentSegments.split(withSentence, zh).filter { it.translate }.map { it.text.trim() })
        val withRomajiTalk = "这本太棒了\nkimochi ii desu ne"
        assertTrue(CommentSegments.split(withRomajiTalk, zh).any { it.translate })
        // The reader asked: all that is not Chinese is sent
        assertTrue(CommentSegments.split(withTitle, zh, force = true).any { it.translate })
        // A romanized word said is no name kept
        assertFalse(isTranslationInto("Kimochi", "Kimochi", zh))
        assertTrue(isTranslationInto("舒服", "Kimochi", zh))
        assertTrue(isTranslationInto("Kronii", "Kronii", zh))
    }

    @Test
    fun looseListing() {
        val zh = TargetLanguage.SimplifiedChinese
        // Pages at the end of the line, under a heading
        val trailing = "目次\nはじめての夜 …… 3\nとなりの奥さん …… 27\n夏の終わりに …… 51"
        val trailingAnalysis = CommentSegments.analyze(trailing, zh)
        assertTrue(trailingAnalysis.listing)
        assertTrue(trailingAnalysis.segments.none { it.translate })
        // Chapters numbered, no heading
        val chapters = "第1話 はじめての夜\n第2話 となりの奥さん\n第3話 夏の終わりに"
        assertTrue(CommentSegments.analyze(chapters, zh).let { it.listing && it.segments.none { s -> s.translate } })
        val englishChapters = "Chapter 1: First Night\nChapter 2: The Wife Next Door\nChapter 3: End of Summer"
        assertTrue(CommentSegments.analyze(englishChapters, zh).listing)
        // Leaders of dashes
        val dashes = "Foo Bar ---------- Artist One\nBaz Qux ---------- Artist Two\nQuux Corge ------- Artist Three"
        assertTrue(CommentSegments.analyze(dashes, zh).listing)
        // Pages in parentheses and in brackets
        assertTrue(CommentSegments.analyze("Contents\nFirst Night (p.3)\nThe Wife Next Door (p.27)\nEnd of Summer (p.51)", zh).listing)
        assertTrue(CommentSegments.analyze("[003] First Night\n[027] The Wife Next Door\n[051] End of Summer", zh).listing)
        // A remark above the list is translated, the list is not
        val remark = "Thanks for the upload! The second story is my favorite.\n\nContents\n001 - Foo / Bar\n021 - Baz / Qux\n045 - Quux / Corge"
        val remarkAnalysis = CommentSegments.analyze(remark, zh)
        assertTrue(remarkAnalysis.listing)
        assertEquals(listOf("Thanks for the upload! The second story is my favorite."), remarkAnalysis.segments.filter { it.translate }.map { it.text })
        assertEquals(remark, remarkAnalysis.segments.joinToString("") { it.text })
        // Not lists: the points of a review, short numbered remarks, ellipses, a link list with a date
        assertFalse(CommentSegments.analyze("Thoughts:\n1. The art is great\n2. The story drags\n3. Too short\n4. Still worth it", zh).listing)
        assertFalse(CommentSegments.analyze("1. Art\n2. Story\n3. Ending", zh).listing)
        assertFalse(CommentSegments.analyze("そうか……\nでも……\nうーん……\nまあ……好きだけど……", zh).listing)
        assertFalse(CommentSegments.analyze("Page 12 is the best...\nAnd 30 too\nLove it\nThanks for uploading\nMore please", zh).listing)
        assertFalse(
            CommentSegments.analyze(
                "图源：https://exhentai.org/g/1/a/\n1：https://exhentai.org/g/2/b/\n2：https://exhentai.org/g/3/c/\n3：https://exhentai.org/g/4/d/\n4：本书\n2026.11.14",
                zh,
            ).listing,
        )
        // The strict list (the one anthologies are split by) stays as it was
        assertFalse(CommentListing.isListing(trailing))
        assertFalse(CommentListing.isListing(chapters))
    }

    @Test
    fun keepAndNotes() {
        val content = """[{"id":1,"text":"[Circle] Title","keep":true},{"id":2,"text":"好"},{"id":"3","text":"x","keep":"true"}]"""
        assertEquals(setOf(1, 3), CommentTranslateApi.parseKept(content))
        assertEquals(mapOf(1 to "[Circle] Title", 2 to "好", 3 to "x"), CommentTranslateApi.parseTranslations(content))
        assertEquals(emptySet(), CommentTranslateApi.parseKept("你好"))
        val user = CommentTranslateApi.userContent(listOf(CommentTranslateApi.Item(1, "kimochi ii", CommentTranslateApi.NOTE_ROMAJI), CommentTranslateApi.Item(2, "hi")))
        assertEquals("""[{"id":1,"text":"kimochi ii","note":"romaji"},{"id":2,"text":"hi"}]""", user)
        val zh = TargetLanguage.SimplifiedChinese
        assertTrue("\"keep\":true" in CommentTranslateApi.systemPrompt(zh))
        assertTrue("romaji" in CommentTranslateApi.systemPrompt(zh))
        assertTrue("do not use keep" in CommentTranslateApi.systemPrompt(zh, force = true))
        assertFalse("do not use keep" in CommentTranslateApi.systemPrompt(zh))
    }
}
