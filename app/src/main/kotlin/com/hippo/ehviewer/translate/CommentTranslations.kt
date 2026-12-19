package com.hippo.ehviewer.translate

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.core.text.parseAsHtml
import com.ehviewer.core.model.GalleryComment
import com.ehviewer.core.util.logcat
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.hippo.ehviewer.Settings
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import splitties.init.appCtx

/** Fork: where the translation of a comment stands; [language] is the language of the comment, null if unknown. */
sealed interface CommentTranslation {
    val language: String?

    /** In the target language already, or without words: nothing to translate. */
    data class NotNeeded(override val language: String?) : CommentTranslation

    /** Being translated; streamed, [partial] is the translation so far. */
    data class Pending(override val language: String?, val partial: String? = null) : CommentTranslation

    data class Done(override val language: String?, val text: String) : CommentTranslation

    data class Failed(override val language: String?, val message: String) : CommentTranslation

    /**
     * Left as written, to be translated only if the reader asks ([CommentTranslations.retranslate]): a list of contents
     * ([toc]), or names and titles the model kept on purpose.
     */
    data class Kept(override val language: String?, val toc: Boolean) : CommentTranslation
}

/**
 * Fork: the translations of the comments, shared by the comments page and the comments on the gallery details. A comment
 * is checked here first: by its scripts ([CommentScript]) Chinese, Japanese and Korean, by ML Kit (offline) any other
 * language. Only the ones not in the target language go to the model ([CommentTranslateApi]), a page of them per
 * request. Translations are kept by the text of the comment in a small file in the cache, so a comment is translated
 * once, and again only once edited. Not in the Room database, whose schema stays as upstream's.
 */
object CommentTranslations {
    private const val TAG = "CommentTranslations"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val states = ConcurrentHashMap<String, MutableState<CommentTranslation?>>()
    private val lock = Any()

    private fun stateCell(key: String): MutableState<CommentTranslation?> = states.computeIfAbsent(key) { mutableStateOf(null) }

    private fun getState(key: String): CommentTranslation? = states[key]?.value

    private fun setState(key: String, value: CommentTranslation?) {
        if (value != null) {
            stateCell(key).value = value
        } else {
            states[key]?.value = null
        }
    }

    // A page of comments per request, but not too long for the model to answer in one go
    private const val MAX_ITEMS_PER_REQUEST = 15
    private const val MAX_CHARS_PER_REQUEST = 4000
    private const val MAX_CACHED = 5000

    val config: TranslateConfig
        get() = TranslateConfig(
            apiUrl = Settings.commentTranslateApiUrl.value,
            apiKey = Settings.commentTranslateApiKey.value,
            model = Settings.commentTranslateModel.value,
            thinking = ThinkingMode.of(Settings.commentTranslateThinking.value),
            shortRequestChars = Settings.commentTranslateThinkingChars.value,
            stream = Settings.commentTranslateStream.value,
        )

    val target: TargetLanguage
        get() = TargetLanguage.of(Settings.commentTranslateTarget.value)

    /** The state of [comment] in the target language, null before it was looked at. Read in composition. */
    fun stateOf(comment: GalleryComment): CommentTranslation? = stateCell(key(comment.comment, target)).value

    /** Translates the [comments] not translated yet (and the failed ones with [retry]), in the background. */
    fun request(comments: List<GalleryComment>, retry: Boolean = false) {
        val config = config
        if (!config.isComplete || comments.isEmpty()) return
        val target = target
        scope.launch { translate(comments, config, target, retry) }
    }

    /**
     * Translates [comment] again, its kept translation dropped: thinking first unless turned off, a short comment
     * translated without it may have been answered rather than translated. One left as written ([CommentTranslation.Kept])
     * is translated in full, titles and contents too: the reader asked for it.
     */
    fun retranslate(comment: GalleryComment) {
        val config = config.let { if (it.thinking == ThinkingMode.OFF) it else it.copy(thinking = ThinkingMode.ON) }
        if (!config.isComplete) return
        val target = target
        val key = key(comment.comment, target)
        val force = getState(key) is CommentTranslation.Kept
        scope.launch {
            val cache = cache()
            synchronized(cache) { cache.remove(key) }
            saveCache()
            synchronized(lock) { setState(key, null) }
            translate(listOf(comment), config, target, retry = true, force = force)
        }
    }

    /** Failed comments are translated again on the next [request], after a change to the API settings. */
    fun forgetFailures() = synchronized(lock) {
        states.values.forEach { if (it.value is CommentTranslation.Failed) it.value = null }
    }

    private suspend fun translate(
        comments: List<GalleryComment>,
        config: TranslateConfig,
        target: TargetLanguage,
        retry: Boolean,
        force: Boolean = false,
    ) {
        val cache = cache()
        val todo = synchronized(lock) {
            comments.mapNotNull { comment ->
                val key = key(comment.comment, target)
                when (getState(key)) {
                    null -> Unit
                    is CommentTranslation.Failed -> if (!retry) return@mapNotNull null
                    else -> return@mapNotNull null
                }
                val text = plainText(comment.comment)
                val entry = synchronized(cache) { cache[key] }
                // Translated at the reader's asking: kept so, whatever the checks below say
                if (entry != null && entry.f) {
                    setState(key, CommentTranslation.Done(entry.l, entry.t))
                    return@mapNotNull null
                }
                if (!force) {
                    // A list of the contents or of the series, or a raw and where to buy it, is left as it is, even if
                    // it was translated by an older version. A remark beside a list of contents is translated
                    val analysis = CommentSegments.analyze(text, target)
                    if (analysis.listing && analysis.segments.none { it.translate }) {
                        setState(key, CommentTranslation.Kept(null, toc = true))
                        return@mapNotNull null
                    }
                    if (CommentSeries.isSeriesList(text) || CommentLinks.isLinksOnly(text)) {
                        setState(key, CommentTranslation.NotNeeded(null))
                        return@mapNotNull null
                    }
                    if (entry != null && entry.k) {
                        setState(key, CommentTranslation.Kept(entry.l, toc = false))
                        return@mapNotNull null
                    }
                    // A kept reply that was no translation (from before the check) is asked for again
                    if (entry != null && isTranslationInto(entry.t, text, target)) {
                        setState(key, CommentTranslation.Done(entry.l, entry.t))
                        return@mapNotNull null
                    }
                }
                setState(key, CommentTranslation.Pending(null))
                key to comment
            }
        }
        if (todo.isEmpty()) return
        try {
            val pending = todo.mapNotNull { (key, comment) ->
                val text = plainText(comment.comment)
                val analysis = CommentSegments.analyze(text, target, force)
                val segments = analysis.segments
                // Detect only on non-target segments so target-language lines (e.g. Chinese) never mask foreign ones
                val toSend = ArrayList<Pair<Int, String>>()
                val notes = ArrayList<String?>()
                var detectedLanguage: String? = null
                segments.forEachIndexed { segIndex, seg ->
                    if (!seg.translate) return@forEachIndexed
                    val detection = detect(seg.text, target)
                    if (detectedLanguage == null && detection.language != null) detectedLanguage = detection.language
                    if (detection.needed) {
                        toSend += segIndex to seg.text
                        notes += if (detection.romaji) CommentTranslateApi.NOTE_ROMAJI else null
                    }
                }
                if (toSend.isNotEmpty()) {
                    setState(key, CommentTranslation.Pending(detectedLanguage))
                    ToTranslate(key, text, segments, toSend, notes, detectedLanguage)
                } else {
                    // Nothing but a list of contents (and names around it) to translate: left as it is, unless asked
                    setState(
                        key,
                        if (analysis.listing) CommentTranslation.Kept(detectedLanguage, toc = true) else CommentTranslation.NotNeeded(detectedLanguage ?: target.primary),
                    )
                    null
                }
            }
            chunks(pending).forEach { chunk -> translateChunk(chunk, config, target, cache, force = force) }
        } finally {
            // Cancelled or crashed half way: translated again next time
            synchronized(lock) { todo.forEach { (key, _) -> if (getState(key) is CommentTranslation.Pending) setState(key, null) } }
        }
    }

    private class ToTranslate(
        val key: String,
        val text: String,
        val segments: List<CommentSegments.Segment>,
        val parts: List<Pair<Int, String>>,
        /** For each of [parts], what the model is told of it ([CommentTranslateApi.NOTE_ROMAJI]), or null. */
        val notes: List<String?>,
        val language: String?,
    ) {
        val sendChars: Int get() = parts.sumOf { it.second.length }

        fun assemble(translatedByPartIndex: Map<Int, String>): String = buildString {
            val bySegment = HashMap<Int, String>()
            parts.forEachIndexed { partIndex, (segIndex, _) ->
                translatedByPartIndex[partIndex]?.let { bySegment[segIndex] = it }
            }
            segments.forEachIndexed { segIndex, seg ->
                append(bySegment[segIndex] ?: seg.text)
            }
        }
    }

    private fun chunks(pending: List<ToTranslate>): List<List<ToTranslate>> {
        val result = mutableListOf<List<ToTranslate>>()
        var current = mutableListOf<ToTranslate>()
        var itemCount = 0
        var chars = 0
        pending.forEach { item ->
            if (current.isNotEmpty() && (itemCount + item.parts.size > MAX_ITEMS_PER_REQUEST || chars + item.sendChars > MAX_CHARS_PER_REQUEST)) {
                result += current
                current = mutableListOf()
                itemCount = 0
                chars = 0
            }
            current += item
            itemCount += item.parts.size
            chars += item.sendChars
        }
        if (current.isNotEmpty()) result += current
        return result
    }

    private suspend fun translateChunk(
        chunk: List<ToTranslate>,
        config: TranslateConfig,
        target: TargetLanguage,
        cache: LinkedHashMap<String, CachedTranslation>,
        isRetry: Boolean = false,
        force: Boolean = false,
    ) {
        // Flatten each comment's translatable segments into sequential API items, mapping item id -> (comment, partIndex)
        val items = ArrayList<CommentTranslateApi.Item>()
        val mapping = ArrayList<Pair<ToTranslate, Int>>()
        val itemIdsByComment = HashMap<ToTranslate, List<Int>>()
        chunk.forEach { comment ->
            val ids = ArrayList<Int>(comment.parts.size)
            comment.parts.forEachIndexed { partIndex, (_, partText) ->
                val id = items.size + 1
                items += CommentTranslateApi.Item(id, partText, comment.notes.getOrNull(partIndex))
                mapping += comment to partIndex
                ids += id
            }
            itemIdsByComment[comment] = ids
        }
        val result = try {
            CommentTranslateApi.translateReplies(config, items, target, strictRetry = isRetry, force = force) { partial ->
                // Streamed: reassemble each comment's segments as translations come in
                val grouped = HashMap<ToTranslate, MutableMap<Int, String>>()
                partial.forEach { (id, text) ->
                    val (comment, partIndex) = mapping.getOrNull(id - 1) ?: return@forEach
                    grouped.getOrPut(comment) { HashMap() }[partIndex] = text
                }
                grouped.forEach { (comment, byPart) ->
                    if (getState(comment.key) is CommentTranslation.Pending) {
                        setState(comment.key, CommentTranslation.Pending(comment.language, comment.assemble(byPart)))
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(TAG) { "Comment translation failed: $e" }
            val message = e.message ?: e.toString()
            chunk.forEach { setState(it.key, CommentTranslation.Failed(it.language, message)) }
            return
        }
        val retryComments = ArrayList<ToTranslate>()
        var savedAny = false
        chunk.forEach { comment ->
            val ids = itemIdsByComment.getValue(comment)
            val translatedParts = HashMap<Int, String>()
            var keptAny = false
            var error: String? = null
            comment.parts.forEachIndexed { partIndex, (_, sourcePart) ->
                val id = ids[partIndex]
                val partText = result.texts[id]?.trim()
                // As it was: a name, a title, a list the model kept
                val echo = partText != null && partText == sourcePart.trim()
                when {
                    partText.isNullOrEmpty() -> error = "No translation in the reply"
                    echo && !force && id in result.kept && mayKeep(sourcePart) -> keptAny = true
                    isTranslationInto(partText, sourcePart, target) -> if (echo) keptAny = true else translatedParts[partIndex] = partText
                    // Asked twice, kept twice: a short name or title, shown as kept rather than as a failure
                    echo && isRetry && !force && mayKeep(sourcePart) && isShort(sourcePart) -> keptAny = true
                    else -> {
                        logcat(TAG) { "Not a translation into ${target.code}: $partText" }
                        error = "Reply not in ${target.displayName}: ${partText.take(40)}"
                    }
                }
            }
            if (error != null) {
                if (!isRetry) {
                    // Short/non-thinking passes occasionally echo short phrases (e.g. "wake up wake up wake up")
                    // unchanged; retry those items once with thinking enabled (if AUTO) and a stricter prompt.
                    setState(comment.key, CommentTranslation.Pending(comment.language))
                    retryComments += comment
                } else {
                    setState(comment.key, CommentTranslation.Failed(comment.language, error!!))
                }
            } else if (translatedParts.isEmpty() && keptAny) {
                setState(comment.key, CommentTranslation.Kept(comment.language, toc = false))
                synchronized(cache) { cache[comment.key] = CachedTranslation(comment.language, comment.text, k = true) }
                savedAny = true
            } else {
                val assembled = comment.assemble(translatedParts)
                setState(comment.key, CommentTranslation.Done(comment.language, assembled))
                synchronized(cache) { cache[comment.key] = CachedTranslation(comment.language, assembled, f = force) }
                savedAny = true
            }
        }
        if (savedAny) saveCache()
        if (retryComments.isNotEmpty()) {
            val retryConfig = if (config.thinking == ThinkingMode.AUTO) config.copy(thinking = ThinkingMode.ON) else config
            translateChunk(retryComments, retryConfig, target, cache, isRetry = true, force = force)
        }
    }

    /** Whether [source] may be kept as written: no sentence in it, in English or in romanized Japanese. */
    private fun mayKeep(source: String): Boolean = !CommentRomaji.isRomajiSentence(source) && source.lines().none { line ->
        val words = CommentWords.latinWords(line)
        words.size >= 4 && CommentWords.talkCount(words) >= 2
    }

    private fun isShort(source: String) = source.trim().length <= 80 && CommentWords.latinWords(source).size <= 10

    private class Detection(val needed: Boolean, val language: String?, val romaji: Boolean = false)

    /** Whether [text] needs translating into [target], its language, and whether it is romanized Japanese. */
    private suspend fun detect(text: String, target: TargetLanguage): Detection = when (val guess = CommentScript.guess(text)) {
        null -> Detection(false, null)
        CommentScript.OTHER -> {
            // A romanized language ("ja-Latn") is no language the reader reads, it is translated;
            // non-CJK script text is never already in a CJK target even if ML Kit mislabels a short phrase.
            val identified = identify(text)
            val romaji = identified == "ja-Latn" || CommentRomaji.isRomaji(text) || CommentRomaji.isRomajiSentence(text)
            val language = if (romaji) CommentScript.JAPANESE else identified
            val needed = romaji || target.primary in setOf(CommentScript.CHINESE, CommentScript.JAPANESE, CommentScript.KOREAN) ||
                language != target.primary
            Detection(needed, language, romaji)
        }
        else -> Detection(guess != target.primary, guess)
    }

    private val identifier by lazy {
        LanguageIdentification.getClient(LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.4f).build())
    }

    /** The language of [text] by ML Kit, null if unsure or if ML Kit fails. */
    private suspend fun identify(text: String): String? = runCatching {
        suspendCancellableCoroutine { cont ->
            identifier.identifyLanguage(text)
                .addOnSuccessListener { cont.resume(it.takeIf { code -> code != "und" }) }
                .addOnFailureListener { cont.resume(null) }
        }
    }.getOrNull()

    /** A language code as its name in the language of the app: "ko" → 韩语. */
    fun languageName(code: String): String {
        val locale = Locale.forLanguageTag(code)
        return locale.getDisplayLanguage(Locale.getDefault()).ifEmpty { code }
    }

    /** The text of a comment without its HTML; images left out. */
    fun plainText(html: String) = html.parseAsHtml().toString().replace('￼', ' ').trim()

    private fun key(html: String, target: TargetLanguage): String {
        val digest = MessageDigest.getInstance("SHA-1").digest((target.code + "\u0000" + html).toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    // The cache of the translations, by key, oldest first. [k]: kept as written ([t] the comment as it was); [f]:
    // translated at the reader's asking, kept so
    @Serializable
    private class CachedTranslation(val l: String? = null, val t: String, val k: Boolean = false, val f: Boolean = false)

    private val json = Json { ignoreUnknownKeys = true }
    private val cacheFile: File
        get() = File(appCtx.cacheDir, "comment_translations.json")
    private var cacheMap: LinkedHashMap<String, CachedTranslation>? = null

    private fun cache(): LinkedHashMap<String, CachedTranslation> = synchronized(this) {
        cacheMap ?: run {
            val loaded = runCatching { json.decodeFromString<Map<String, CachedTranslation>>(cacheFile.readText()) }.getOrNull().orEmpty()
            LinkedHashMap(loaded).also { cacheMap = it }
        }
    }

    private fun saveCache() {
        val cache = cache()
        val text = synchronized(cache) {
            while (cache.size > MAX_CACHED) cache.remove(cache.keys.first())
            json.encodeToString<Map<String, CachedTranslation>>(cache)
        }
        runCatching { cacheFile.writeText(text) }.onFailure { logcat(TAG) { "Saving comment translations failed: $it" } }
    }

    /** How many translations are kept, and the size of their file in bytes. */
    fun cacheInfo(): Pair<Int, Long> = cache().let { synchronized(it) { it.size } } to cacheFile.length()

    fun clearCache() {
        val cache = cache()
        synchronized(cache) { cache.clear() }
        cacheFile.delete()
        synchronized(lock) { states.values.forEach { it.value = null } }
    }
}
