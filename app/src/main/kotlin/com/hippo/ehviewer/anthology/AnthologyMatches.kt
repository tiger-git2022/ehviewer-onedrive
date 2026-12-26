package com.hippo.ehviewer.anthology

import android.text.Spanned
import android.text.style.URLSpan
import androidx.core.text.getSpans
import androidx.core.text.parseAsHtml
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryComment
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.chapters.ChapterSource
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.client.data.FavListUrlBuilder
import com.hippo.ehviewer.sync.CLOUD_SLOT_COUNT
import com.hippo.ehviewer.sync.CloudFavorites
import com.hippo.ehviewer.sync.FavoritesIndexSync
import com.hippo.ehviewer.todownload.ToDownload
import com.hippo.ehviewer.wnacg.isWnacg
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import splitties.init.appCtx

/** Fork: the contents list of a gallery: the comment [commentId] listing them and its [entries]. */
data class AnthologyContents(val commentId: Long, val entries: List<TocEntry>)

/** Fork: the favorites found for the entries of a contents list, by [TocEntry.key]. */
@Serializable
data class AnthologyMatchResult(
    val gid: Long,
    val matches: Map<String, List<ChapterSource>>,
    val time: Long = System.currentTimeMillis(),
    val version: Int = VERSION,
) {
    companion object {
        const val VERSION = 2
    }
}

sealed interface AnthologyMatchState {
    /** [done] of the [total] names searched. */
    data class Running(val done: Int, val total: Int) : AnthologyMatchState
    data class Done(val result: AnthologyMatchResult) : AnthologyMatchState
    data class Failed(val message: String) : AnthologyMatchState
}

/**
 * Fork: the works of an anthology or a magazine issue the user has as favorites of their own, found by the contents
 * list a comment gives ([AnthologyToc]): the favorites of each artist (romanized and as written, the cloud ones
 * searched on the site and the local ones), the one of the same title ([AnthologyTitles]). The reverse of the
 * tankoubon compare of chapters/ChapterCompare.kt, by titles instead of thumbnails.
 */
object AnthologyMatches {
    private const val TAG = "AnthologyMatches"

    /** The pages of favorites searched at most per name. */
    private const val MAX_FAVORITE_PAGES = 3

    /** Between two searches, not to be taken for a crawler. */
    private const val SEARCH_GAP = 500L

    /** Found again after a day: favorites are added since. */
    private const val KEEP_MS = 24 * 60 * 60 * 1000L

    /** The favorites of a name searched lately, kept a while: the artists of one magazine are those of the next. */
    private const val NAME_CACHE_MS = 15 * 60 * 1000L

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val json = Json { ignoreUnknownKeys = true }
    private val resultDir get() = File(appCtx.filesDir, "anthology_match")
    private val jobs = HashMap<Long, Job>()
    // Fork: serialize heavy matching runs so opening several anthologies in a row never runs parallel 150k scans
    private val matchGate = Mutex()
    private val searchGate = Mutex()
    private val byName = ConcurrentHashMap<String, Pair<Long, List<GalleryInfo>>>()
    private val contentsCache = ConcurrentHashMap<Long, Pair<String, AnthologyContents?>>()

    private val mutableStates = MutableStateFlow<Map<Long, AnthologyMatchState>>(emptyMap())
    val states: StateFlow<Map<Long, AnthologyMatchState>> = mutableStates.asStateFlow()

    /** The text of a comment as shown, with its links, see [AnthologyToc.parse]. */
    fun textOf(comment: GalleryComment): Pair<String, List<TextLink>> = textOf(comment.comment.parseAsHtml())

    fun textOf(spanned: Spanned): Pair<String, List<TextLink>> {
        val links = spanned.getSpans<URLSpan>().map { TextLink(spanned.getSpanStart(it), spanned.getSpanEnd(it), it.url) }
        return spanned.toString() to links
    }

    /** The contents list among [comments] of the gallery [gid] of [pages] pages: the longest one. */
    fun contentsOf(gid: Long, pages: Int, comments: List<GalleryComment>): AnthologyContents? {
        val signature = comments.joinToString(",") { "${it.id}:${it.comment.length}" } + "/$pages"
        contentsCache[gid]?.takeIf { it.first == signature }?.let { return it.second }
        val found = comments.mapNotNull { comment ->
            val (text, links) = textOf(comment)
            runCatching { AnthologyToc.parse(text, links, gid, pages) }.onFailure { logcat(TAG, it) }.getOrNull()?.let { AnthologyContents(comment.id, it) }
        }.maxByOrNull { it.entries.size }
        contentsCache[gid] = signature to found
        return found
    }

    /** The result kept for [gid], loaded into [states] once; null when there is none or it is old. */
    private fun load(gid: Long): AnthologyMatchResult? {
        (mutableStates.value[gid] as? AnthologyMatchState.Done)?.let { return it.result }
        val file = File(resultDir, "$gid.json")
        val result = runCatching { json.decodeFromString(AnthologyMatchResult.serializer(), file.readText()) }.getOrNull() ?: return null
        if (result.version < AnthologyMatchResult.VERSION) return null
        mutableStates.update { if (gid in it) it else it + (gid to AnthologyMatchState.Done(result)) }
        return result
    }

    /** Finds the favorites of the [contents] of [gid]; again when [force], or when what was kept is old or of other entries. */
    fun start(gid: Long, contents: AnthologyContents, force: Boolean = false) {
        synchronized(jobs) {
            if (jobs[gid]?.isActive == true) return
            val kept = load(gid)
            val keys = contents.entries.map { it.key }.toSet()
            if (!force && kept != null && System.currentTimeMillis() - kept.time < KEEP_MS && keys.all { it in kept.matches }) return
            jobs[gid] = scope.launch {
                try {
                    val result = match(gid, contents.entries, force)
                    runCatching {
                        resultDir.mkdirs()
                        File(resultDir, "$gid.json").writeText(json.encodeToString(AnthologyMatchResult.serializer(), result))
                    }.onFailure { logcat(TAG, it) }
                    set(gid, AnthologyMatchState.Done(result))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat(TAG, e)
                    // What was found before stays shown
                    if (kept == null) set(gid, AnthologyMatchState.Failed(e.message ?: e.javaClass.simpleName))
                }
            }
        }
    }

    private fun set(gid: Long, state: AnthologyMatchState) = mutableStates.update { it + (gid to state) }

    private suspend fun match(gid: Long, entries: List<TocEntry>, force: Boolean): AnthologyMatchResult = matchGate.withLock {
        val local = runCatching { EhDB.getLocalFavoritesWithGallery().map { it.second } }.onFailure { logcat(TAG, it) }.getOrDefault(emptyList())
        val localByGid = HashMap<Long, GalleryInfo>(local.size * 2).apply {
            local.forEach { put(it.gid, it) }
        }
        val toDownload = ToDownload.gids.value
        val cloud = if (Settings.hasSignedIn.value) {
            runCatching { FavoritesIndexSync.cloudFavorites() }.onFailure { logcat(TAG, it) }.getOrNull()
        } else {
            null
        }
        val slotNames = cloud?.slotNames.orEmpty()

        // Fast local path when cloud favorites are already synced (avoids 10-30 E-Hentai requests per anthology)
        if (!force && cloud != null && cloud.refreshedAt > 0L) {
            return@withLock matchFromCache(
                gid = gid,
                entries = entries,
                cloud = cloud,
                local = local,
                localByGid = localByGid,
                toDownload = toDownload,
            )
        }

        // Only index cloud gids referenced by explicit gallery links or search results instead of all 150k galleries
        val linkedGids = entries.mapNotNullTo(HashSet()) { it.galleryLink?.first }
        val linkedCloudByGid = HashMap<Long, com.hippo.ehviewer.sync.IndexedGallery>(linkedGids.size * 2)
        if (cloud != null && linkedGids.isNotEmpty()) {
            cloud.galleries.forEach { if (it.gid in linkedGids) linkedCloudByGid[it.gid] = it }
        }

        fun linkedSource(link: Pair<Long, String>): ChapterSource? {
            val (linkedGid, linkedToken) = link
            if (linkedGid == gid || isWnacg(linkedGid)) return null
            val cloudEntry = linkedCloudByGid[linkedGid]
            val localEntry = localByGid[linkedGid]
            if (cloudEntry == null && localEntry == null) return null
            val folders = FavoriteFolders.folderNamesOf(
                gid = linkedGid,
                cloudSlot = cloudEntry?.slot?.takeIf { it in 0 until CLOUD_SLOT_COUNT },
                isLocal = localEntry != null,
                slotNames = slotNames,
                toDownload = toDownload,
            )
            val title = cloud?.japaneseTitles?.get(linkedGid)?.takeIf { it.isNotBlank() }
                ?: cloudEntry?.titleJpn?.takeIf { it.isNotBlank() }
                ?: localEntry?.titleJpn?.takeIf { it.isNotBlank() }
                ?: cloudEntry?.title?.takeIf { it.isNotBlank() }
                ?: localEntry?.title?.takeIf { it.isNotBlank() }
                ?: linkedGid.toString()
            val token = cloudEntry?.token?.ifEmpty { null } ?: localEntry?.token?.ifEmpty { null } ?: linkedToken
            return ChapterSource(linkedGid, token, title, localEntry?.thumbKey, folders.takeIf { it.isNotEmpty() }?.joinToString("、"))
        }

        // An entry of no names (a title alone) is searched by its title; entries with only a gallery link need no search
        val queries = entries.filter { it.title != null }.associateWith { entry ->
            entry.names.map { it.text }.ifEmpty { listOf(entry.title!!) }.distinctBy { it.lowercase() }
        }
        val names = queries.values.flatten().distinctBy { it.lowercase() }
        val kept = load(gid)
        if (kept == null && names.isNotEmpty()) set(gid, AnthologyMatchState.Running(0, names.size))
        val found = HashMap<String, List<GalleryInfo>>()
        names.forEachIndexed { index, name ->
            found[name.lowercase()] = favoritesOf(name, local)
            if (kept == null) set(gid, AnthologyMatchState.Running(index + 1, names.size))
        }
        // Japanese titles for those without, to tell the work by its title as listed
        val all = found.values.flatten().distinctBy { it.gid }.filter { it.gid != gid && !isWnacg(it.gid) && !isAnthologyChapter(it.gid) }
        val withoutJpn = all.filter { it.titleJpn.isNullOrBlank() }
        if (withoutJpn.isNotEmpty()) runCatching { EhEngine.fillGalleryListByApi(withoutJpn, EhUrl.referer) }.onFailure { logcat(TAG, it) }
        val foundGids = all.mapTo(HashSet(all.size * 2)) { it.gid }
        val foundCloudSlots = HashMap<Long, Int>(foundGids.size * 2)
        if (cloud != null && foundGids.isNotEmpty()) {
            cloud.galleries.forEach { if (it.gid in foundGids && it.slot in 0 until CLOUD_SLOT_COUNT) foundCloudSlots[it.gid] = it.slot }
        }

        fun folderOf(info: GalleryInfo): String? = FavoriteFolders.folderNamesOf(
            gid = info.gid,
            favoriteName = info.favoriteName,
            favoriteSlot = info.favoriteSlot,
            cloudSlot = foundCloudSlots[info.gid],
            isLocal = info.gid in localByGid,
            slotNames = slotNames,
            toDownload = toDownload,
        ).takeIf { it.isNotEmpty() }?.joinToString("、")

        val matches = entries.associate { entry ->
            val sources = ArrayList<ChapterSource>()
            entry.galleryLink?.let(::linkedSource)?.let { sources += it }
            AnthologyChapters.encodeGid(gid, entry.first, entry.last)?.let { chapterGid ->
                localByGid[chapterGid]?.let { fav ->
                    sources += ChapterSource(
                        gid = fav.gid,
                        token = fav.token,
                        title = fav.titleJpn?.takeIf(String::isNotBlank) ?: fav.title ?: fav.gid.toString(),
                        thumbKey = fav.thumbKey,
                        favoriteFolder = folderOf(fav),
                    )
                }
            }
            val title = entry.title
            if (title != null) {
                queries[entry].orEmpty().flatMap { found[it.lowercase()].orEmpty() }.distinctBy { it.gid }
                    .filter { it.gid != gid && !isWnacg(it.gid) && sources.none { s -> s.gid == it.gid } }
                    .filter { info -> listOfNotNull(info.title, info.titleJpn).any { AnthologyTitles.matches(title, it) } }
                    .mapTo(sources) {
                        ChapterSource(
                            gid = it.gid,
                            token = it.token,
                            title = it.titleJpn?.takeIf(String::isNotBlank) ?: it.title ?: it.gid.toString(),
                            thumbKey = it.thumbKey,
                            favoriteFolder = folderOf(it),
                        )
                    }
            }
            entry.key to sources
        }
        return@withLock AnthologyMatchResult(gid, matches)
    }

    /**
     * Fork: matches TOC [entries] directly against the cached [cloud] favorites and [local] favorites in a single
     * streaming pass with zero network calls, zero 150k candidate-list/folder allocations, and zero regex allocations
     * for non-matching galleries (see [AnthologyTitles.key]).
     */
    internal suspend fun matchFromCache(
        gid: Long,
        entries: List<TocEntry>,
        cloud: CloudFavorites,
        local: List<GalleryInfo>,
        localByGid: Map<Long, GalleryInfo> = HashMap<Long, GalleryInfo>(local.size * 2).apply { local.forEach { put(it.gid, it) } },
        toDownload: Set<Long> = emptySet(),
        folderFor: (gid: Long, cloudSlot: Int?, isLocal: Boolean, slotNames: List<String>, toDownload: Set<Long>) -> String? = { id, slot, isLoc, names, td ->
            FavoriteFolders.folderNamesOf(
                gid = id,
                cloudSlot = slot?.takeIf { it in 0 until CLOUD_SLOT_COUNT },
                isLocal = isLoc,
                slotNames = names,
                toDownload = td,
            ).takeIf { it.isNotEmpty() }?.joinToString("、")
        },
        localFolderFor: (gid: Long, toDownload: Set<Long>) -> String = FavoriteFolders::localFolderName,
    ): AnthologyMatchResult {
        val slotNames = cloud.slotNames
        val linkedGids = entries.mapNotNullTo(HashSet()) { it.galleryLink?.first }
        val linkedCloudByGid = if (linkedGids.isEmpty()) {
            emptyMap()
        } else {
            HashMap<Long, com.hippo.ehviewer.sync.IndexedGallery>(linkedGids.size * 2).apply {
                cloud.galleries.forEach { if (it.gid in linkedGids) put(it.gid, it) }
            }
        }

        fun linkedSource(link: Pair<Long, String>): ChapterSource? {
            val (linkedGid, linkedToken) = link
            if (linkedGid == gid || isWnacg(linkedGid)) return null
            val cloudEntry = linkedCloudByGid[linkedGid]
            val localEntry = localByGid[linkedGid]
            if (cloudEntry == null && localEntry == null) return null
            val folder = folderFor(linkedGid, cloudEntry?.slot, localEntry != null, slotNames, toDownload)
            val title = cloud.japaneseTitles[linkedGid]?.takeIf { it.isNotBlank() }
                ?: cloudEntry?.titleJpn?.takeIf { it.isNotBlank() }
                ?: localEntry?.titleJpn?.takeIf { it.isNotBlank() }
                ?: cloudEntry?.title?.takeIf { it.isNotBlank() }
                ?: localEntry?.title?.takeIf { it.isNotBlank() }
                ?: linkedGid.toString()
            val token = cloudEntry?.token?.ifEmpty { null } ?: localEntry?.token?.ifEmpty { null } ?: linkedToken
            return ChapterSource(linkedGid, token, title, localEntry?.thumbKey, folder)
        }

        class PreparedEntry(
            val key: String,
            val entryKey: String,
            val entryParts: Set<String>,
            val lowerNames: List<String>,
            val needArtist: Boolean,
            val sources: ArrayList<ChapterSource>,
            val seenGids: HashSet<Long>,
        )

        val sourcesByKey = LinkedHashMap<String, ArrayList<ChapterSource>>(entries.size * 2)
        val exactByKey = HashMap<String, ArrayList<PreparedEntry>>(entries.size * 2)
        val longEntries = ArrayList<PreparedEntry>(entries.size)

        entries.forEach { entry ->
            val sources = ArrayList<ChapterSource>()
            val seenGids = HashSet<Long>()
            entry.galleryLink?.let(::linkedSource)?.let {
                if (seenGids.add(it.gid)) sources += it
            }
            AnthologyChapters.encodeGid(gid, entry.first, entry.last)?.let { chapterGid ->
                localByGid[chapterGid]?.let { fav ->
                    if (seenGids.add(fav.gid)) {
                        sources += ChapterSource(
                            gid = fav.gid,
                            token = fav.token,
                            title = fav.titleJpn?.takeIf(String::isNotBlank) ?: fav.title ?: fav.gid.toString(),
                            thumbKey = fav.thumbKey,
                            favoriteFolder = localFolderFor(fav.gid, toDownload),
                        )
                    }
                }
            }
            sourcesByKey[entry.key] = sources
            val title = entry.title ?: return@forEach
            val entryKey = AnthologyTitles.key(title)
            if (entryKey.isEmpty()) return@forEach
            val lowerNames = entry.names.map { it.text.lowercase() }
            val prepared = PreparedEntry(
                key = entry.key,
                entryKey = entryKey,
                entryParts = AnthologyTitles.partsOf(title),
                lowerNames = lowerNames,
                needArtist = entryKey.length < AnthologyTitles.MIN_CONTAINED && lowerNames.isNotEmpty(),
                sources = sources,
                seenGids = seenGids,
            )
            exactByKey.getOrPut(entryKey) { ArrayList(1) } += prepared
            if (entryKey.length >= AnthologyTitles.MIN_CONTAINED) {
                longEntries += prepared
            }
        }

        if (exactByKey.isEmpty() && longEntries.isEmpty()) {
            return AnthologyMatchResult(gid, sourcesByKey)
        }

        fun hasArtist(
            lowerNames: List<String>,
            t0: String?,
            t1: String?,
            t2: String?,
            t3: String?,
            t4: String?,
            uploader: String?,
            tags: List<String>?,
        ): Boolean = lowerNames.any { n ->
            t0?.lowercase()?.contains(n) == true ||
                t1?.lowercase()?.contains(n) == true ||
                t2?.lowercase()?.contains(n) == true ||
                t3?.lowercase()?.contains(n) == true ||
                t4?.lowercase()?.contains(n) == true ||
                uploader?.lowercase()?.contains(n) == true ||
                tags?.any { it.lowercase().substringAfter(':') == n } == true
        }

        fun checkTitle(
            candidateGid: Long,
            rawTitle: String,
            onMatch: (PreparedEntry) -> Boolean,
            buildSource: () -> ChapterSource,
        ) {
            val galleryKey = AnthologyTitles.key(rawTitle)
            if (galleryKey.isEmpty()) return
            var galleryParts: Set<String>? = null
            fun partsAgree(entryParts: Set<String>): Boolean {
                if (entryParts.isEmpty()) return true
                val pb = galleryParts ?: AnthologyTitles.partsOf(rawTitle).also { galleryParts = it }
                return pb.isEmpty() || entryParts.any { it in pb }
            }
            var builtSource: ChapterSource? = null
            exactByKey[galleryKey]?.forEach { pe ->
                if (candidateGid in pe.seenGids) return@forEach
                if (!partsAgree(pe.entryParts)) return@forEach
                if (pe.needArtist && !onMatch(pe)) return@forEach
                if (pe.seenGids.add(candidateGid)) {
                    pe.sources += builtSource ?: buildSource().also { builtSource = it }
                }
            }
            if (galleryKey.length >= AnthologyTitles.MIN_CONTAINED && longEntries.isNotEmpty()) {
                for (i in 0 until longEntries.size) {
                    val pe = longEntries[i]
                    if (candidateGid in pe.seenGids) continue
                    val ek = pe.entryKey
                    if (ek == galleryKey) continue
                    if (ek !in galleryKey && galleryKey !in ek) continue
                    if (!partsAgree(pe.entryParts)) continue
                    if (pe.seenGids.add(candidateGid)) {
                        pe.sources += builtSource ?: buildSource().also { builtSource = it }
                    }
                }
            }
        }

        val ctx = currentCoroutineContext()
        val seenCloud = HashSet<Long>(minOf(local.size, cloud.galleries.size) * 2)
        val cloudGalleries = cloud.galleries
        for (i in 0 until cloudGalleries.size) {
            if (i and 2047 == 0) ctx.ensureActive()
            val g = cloudGalleries[i]
            val cg = g.gid
            if (cg == gid || isWnacg(cg)) continue
            val localInfo = localByGid[cg]
            if (localInfo != null) seenCloud.add(cg)
            val t0 = g.title?.takeIf { it.isNotBlank() }
            val jpn = cloud.japaneseTitles[cg]?.takeIf { it.isNotBlank() }
                ?: g.titleJpn?.takeIf { it.isNotBlank() }
                ?: localInfo?.titleJpn?.takeIf { it.isNotBlank() }
            val def = cloud.defaultTitles[cg]?.takeIf { it.isNotBlank() }
                ?: cloud.pandaTitles[cg]?.takeIf { it.isNotBlank() }
            val t3 = localInfo?.title?.takeIf { it.isNotBlank() }
            val t4 = localInfo?.titleJpn?.takeIf { it.isNotBlank() }

            var cachedSource: ChapterSource? = null
            val buildSource: () -> ChapterSource = {
                cachedSource ?: ChapterSource(
                    gid = cg,
                    token = g.token,
                    title = jpn ?: t0 ?: cg.toString(),
                    thumbKey = localInfo?.thumbKey,
                    favoriteFolder = folderFor(cg, g.slot, localInfo != null, slotNames, toDownload),
                ).also { cachedSource = it }
            }
            val artistCheck: (PreparedEntry) -> Boolean = { pe ->
                hasArtist(pe.lowerNames, t0, jpn, def, t3, t4, g.uploader ?: localInfo?.uploader, localInfo?.simpleTags)
            }

            if (t0 != null) checkTitle(cg, t0, artistCheck, buildSource)
            if (jpn != null && jpn != t0) checkTitle(cg, jpn, artistCheck, buildSource)
            if (def != null && def != t0 && def != jpn) checkTitle(cg, def, artistCheck, buildSource)
            if (t3 != null && t3 != t0 && t3 != jpn && t3 != def) checkTitle(cg, t3, artistCheck, buildSource)
            if (t4 != null && t4 != t0 && t4 != jpn && t4 != def && t4 != t3) checkTitle(cg, t4, artistCheck, buildSource)
        }

        for (i in 0 until local.size) {
            if (i and 2047 == 0) ctx.ensureActive()
            val info = local[i]
            val lg = info.gid
            if (lg == gid || isWnacg(lg) || lg in seenCloud) continue
            val t0 = info.title?.takeIf { it.isNotBlank() }
            val t1 = info.titleJpn?.takeIf { it.isNotBlank() }
            if (t0 == null && t1 == null) continue

            var cachedSource: ChapterSource? = null
            val buildSource: () -> ChapterSource = {
                cachedSource ?: ChapterSource(
                    gid = lg,
                    token = info.token,
                    title = t1 ?: t0 ?: lg.toString(),
                    thumbKey = info.thumbKey,
                    favoriteFolder = localFolderFor(lg, toDownload),
                ).also { cachedSource = it }
            }
            val artistCheck: (PreparedEntry) -> Boolean = { pe ->
                hasArtist(pe.lowerNames, t0, t1, null, null, null, info.uploader, info.simpleTags)
            }

            if (t0 != null) checkTitle(lg, t0, artistCheck, buildSource)
            if (t1 != null && t1 != t0) checkTitle(lg, t1, artistCheck, buildSource)
        }

        return AnthologyMatchResult(gid, sourcesByKey)
    }

    /** The favorites of [name]: the cloud ones searched on the site, the local ones by their titles and tags. */
    private suspend fun favoritesOf(name: String, local: List<GalleryInfo>): List<GalleryInfo> {
        val key = name.lowercase()
        byName[key]?.takeIf { System.currentTimeMillis() - it.first < NAME_CACHE_MS }?.let { return it.second }
        val found = LinkedHashMap<Long, GalleryInfo>()
        if (Settings.hasSignedIn.value) {
            searchGate.withLock {
                runCatching {
                    val builder = FavListUrlBuilder(FavListUrlBuilder.FAV_CAT_ALL, name)
                    repeat(MAX_FAVORITE_PAGES) {
                        val result = EhEngine.getFavorites(builder.build())
                        delay(SEARCH_GAP)
                        result.galleryInfoList.forEach { found.putIfAbsent(it.gid, it) }
                        val next = result.next ?: return@runCatching
                        builder.setIndex(next, true)
                    }
                }.onFailure { if (it is CancellationException) throw it else logcat(TAG, it) }
            }
        }
        local.filter { it.has(key) }.forEach { found.putIfAbsent(it.gid, it) }
        val list = found.values.map {
            BaseGalleryInfo(
                gid = it.gid,
                token = it.token,
                title = it.title,
                titleJpn = it.titleJpn,
                thumbKey = it.thumbKey,
                pages = it.pages,
                favoriteSlot = it.favoriteSlot,
                favoriteName = it.favoriteName,
            )
        }
        byName[key] = System.currentTimeMillis() to list
        return list
    }

    private fun GalleryInfo.has(name: String) = title?.lowercase()?.contains(name) == true || titleJpn?.lowercase()?.contains(name) == true ||
        simpleTags?.any { it.lowercase().substringAfter(':') == name } == true
}
