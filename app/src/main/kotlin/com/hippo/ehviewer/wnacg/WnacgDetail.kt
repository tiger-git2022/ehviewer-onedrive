package com.hippo.ehviewer.wnacg

import androidx.collection.SieveCache
import arrow.fx.coroutines.parMap
import com.ehviewer.core.files.metadataOrNull
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryComment
import com.ehviewer.core.model.GalleryCommentList
import com.ehviewer.core.model.GalleryDetail
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.model.GalleryPreview
import com.ehviewer.core.model.GalleryTag
import com.ehviewer.core.model.GalleryTagGroup
import com.ehviewer.core.model.PowerStatus
import com.ehviewer.core.model.TagNamespace
import com.ehviewer.core.model.V1GalleryPreview
import com.ehviewer.core.model.VoteStatus
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.chapters.Wnacg
import com.hippo.ehviewer.client.EhTagDatabase
import com.hippo.ehviewer.client.TitleCreators
import com.hippo.ehviewer.client.data.fillInfo
import com.hippo.ehviewer.client.parser.ParserUtils
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.archiveFile
import com.hippo.ehviewer.util.FileUtils
import kotlinx.coroutines.CancellationException
import moe.tarsin.coroutines.runSuspendCatching
import okio.Path

// Fork: the details of an album of 紳士漫畫, see WnacgGalleries.kt

/** The details of album [gid] from its page. [info] is the album as listed, for what its page does not tell. */
suspend fun wnacgDetail(gid: Long, info: GalleryInfo?): GalleryDetail {
    val aid = -gid
    val album = Wnacg.album(aid)
    val created = album.created.takeIf { it > 0 }?.let(ParserUtils::formatDate)
    val title = album.title.ifBlank { info?.title }
    val base = BaseGalleryInfo(
        gid = gid,
        token = WNACG_TOKEN,
        title = title,
        thumbKey = album.cover ?: info?.thumbKey ?: album.thumbnails.firstOrNull()?.second,
        category = if (album.category > 0) wnacgCategory(album.category) else info?.category ?: wnacgCategory(0),
        // The list tells the time to the minute, the page only the day
        posted = info?.posted ?: created,
        uploader = album.uploader,
        rating = 0f,
        pages = album.pages.takeIf { it > 0 } ?: info?.pages ?: album.thumbnails.size,
        favoriteSlot = info?.favoriteSlot ?: GalleryInfo.NOT_FAVORITED,
    )
    val tagGroups = wnacgTagGroups(title.orEmpty(), album.tags, album.category)
    val namespacedSimpleTags = tagGroups.flatMap { group -> group.tags.map { "${group.namespace.value}:${it.text}" } }.distinct()
    val language = when (wnacgLanguage(album.category)) {
        "ZH" -> "Chinese"
        "EN" -> "English"
        "JA" -> "Japanese"
        else -> info?.simpleLanguage?.let { if (it == "ZH") "Chinese" else if (it == "EN") "English" else null }
    }
    val description = album.description.takeIf { it.isNotBlank() }?.let { text ->
        wnacgComment(Wnacg.Comment(-1, album.uploader.orEmpty(), album.created, text, 0), uploader = true)
    }
    val comments = listOfNotNull(description) + album.comments.map { wnacgComment(it) }
    return GalleryDetail(
        galleryInfo = base,
        language = language,
        size = cachedOrLocalWnacgSize(gid),
        tagGroups = tagGroups,
        comments = GalleryCommentList(comments, hasMore = album.commentCount > album.comments.size),
        previewList = wnacgPreviews(album.thumbnails),
    ).apply {
        fillInfo()
        simpleTags = namespacedSimpleTags.ifEmpty { info?.simpleTags }
        // Its language is the one of its category, also for a title that tells another
        if (language == "Japanese") simpleLanguage = null
    }
}

/**
 * Fork: splits flat 紳士漫畫 [rawTags] (which previously all landed in [TagNamespace.Temp]) into [TagNamespace.Group],
 * [TagNamespace.Artist], [TagNamespace.Cosplayer], and remaining [TagNamespace.Temp] tags, also extracting creators
 * from [title] when [rawTags] omitted them.
 */
internal fun wnacgTagGroups(
    title: String,
    rawTags: List<String>,
    category: Int = 0,
    findTag: (TagNamespace, String) -> String? = EhTagDatabase::findTag,
    isNonCreatorInDb: (String) -> Boolean = EhTagDatabase::hasNonCreatorTag,
): List<GalleryTagGroup> {
    val parsed = TitleCreators.parse(title)
    val isCosplay = category == 3
    val titleGroupKeys = parsed.groups.map(TitleCreators::compactKey).toSet()
    val titleArtistKeys = parsed.artists.map(TitleCreators::compactKey).toSet()
    val titleSingleKeys = parsed.singles.map(TitleCreators::compactKey).toSet()

    val groups = LinkedHashSet<String>()
    val artists = LinkedHashSet<String>()
    val cosplayers = LinkedHashSet<String>()
    val addedKeys = HashSet<String>()
    val remainingTemp = ArrayList<String>()

    fun canonicalFallback(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.all { it.code <= 0x7f }) trimmed.lowercase() else trimmed
    }

    fun addCreator(ns: TagNamespace, tag: String, sourceRaw: String) {
        val bucket = when (ns) {
            TagNamespace.Group -> groups
            TagNamespace.Cosplayer -> cosplayers
            else -> artists
        }
        val tagKey = TitleCreators.compactKey(tag)
        val sourceKey = TitleCreators.compactKey(sourceRaw)
        if (tagKey !in addedKeys) {
            bucket += tag
            addedKeys += tagKey
        }
        addedKeys += sourceKey
    }

    fun resolveWithOrder(raw: String, order: List<TagNamespace>): Pair<TagNamespace, String>? {
        for (ns in order) {
            val found = runCatching { findTag(ns, raw) }.getOrNull()
            if (found != null) return ns to found
        }
        return null
    }

    val artistOrder = if (isCosplay) {
        listOf(TagNamespace.Cosplayer, TagNamespace.Artist)
    } else {
        listOf(TagNamespace.Artist, TagNamespace.Cosplayer)
    }
    val singleOrder = if (isCosplay) {
        listOf(TagNamespace.Cosplayer, TagNamespace.Artist, TagNamespace.Group)
    } else {
        listOf(TagNamespace.Artist, TagNamespace.Group, TagNamespace.Cosplayer)
    }
    val groupOrder = listOf(TagNamespace.Group, TagNamespace.Artist)

    // Pass 1: classify flat wnacg tags, moving identified creators out of Temp
    for (raw in rawTags) {
        val tag = raw.trim()
        if (tag.isEmpty()) continue
        val key = TitleCreators.compactKey(tag)
        when {
            key in titleArtistKeys -> {
                val (ns, resolved) = resolveWithOrder(tag, artistOrder)
                    ?: ((if (isCosplay) TagNamespace.Cosplayer else TagNamespace.Artist) to canonicalFallback(tag))
                addCreator(ns, resolved, tag)
            }
            key in titleGroupKeys -> {
                val (ns, resolved) = resolveWithOrder(tag, groupOrder)
                    ?: (TagNamespace.Group to canonicalFallback(tag))
                addCreator(ns, resolved, tag)
            }
            key in titleSingleKeys -> {
                val (ns, resolved) = resolveWithOrder(tag, singleOrder)
                    ?: ((if (isCosplay) TagNamespace.Cosplayer else TagNamespace.Artist) to canonicalFallback(tag))
                addCreator(ns, resolved, tag)
            }
            tag.length >= 2 && !TitleCreators.isNonCreatorTag(tag) && !runCatching { isNonCreatorInDb(tag) }.getOrDefault(false) -> {
                val matched = resolveWithOrder(tag, singleOrder)
                if (matched != null) {
                    addCreator(matched.first, matched.second, tag)
                } else {
                    remainingTemp += tag
                }
            }
            else -> remainingTemp += tag
        }
    }

    // Pass 2: include creators from the title's leading bracket if wnacg tags did not list them
    for (group in parsed.groups) {
        if (TitleCreators.compactKey(group) in addedKeys) continue
        val (ns, resolved) = resolveWithOrder(group, groupOrder) ?: (TagNamespace.Group to canonicalFallback(group))
        addCreator(ns, resolved, group)
    }
    for (artist in parsed.artists) {
        if (TitleCreators.compactKey(artist) in addedKeys) continue
        val (ns, resolved) = resolveWithOrder(artist, artistOrder)
            ?: ((if (isCosplay) TagNamespace.Cosplayer else TagNamespace.Artist) to canonicalFallback(artist))
        addCreator(ns, resolved, artist)
    }
    for (single in parsed.singles) {
        if (TitleCreators.compactKey(single) in addedKeys) continue
        val (ns, resolved) = resolveWithOrder(single, singleOrder)
            ?: ((if (isCosplay) TagNamespace.Cosplayer else TagNamespace.Artist) to canonicalFallback(single))
        addCreator(ns, resolved, single)
    }

    return buildList {
        if (groups.isNotEmpty()) {
            add(GalleryTagGroup(TagNamespace.Group, groups.map { GalleryTag(it, PowerStatus.Active, VoteStatus.None) }))
        }
        if (artists.isNotEmpty()) {
            add(GalleryTagGroup(TagNamespace.Artist, artists.map { GalleryTag(it, PowerStatus.Active, VoteStatus.None) }))
        }
        if (cosplayers.isNotEmpty()) {
            add(GalleryTagGroup(TagNamespace.Cosplayer, cosplayers.map { GalleryTag(it, PowerStatus.Active, VoteStatus.None) }))
        }
        if (remainingTemp.isNotEmpty()) {
            add(GalleryTagGroup(TagNamespace.Temp, remainingTemp.distinct().map { GalleryTag(it, PowerStatus.Active, VoteStatus.None) }))
        }
    }
}

private const val WNACG_SIZE_SAMPLES = 8
private const val WNACG_SIZE_CONCURRENCY = 4
private val wnacgSizeCache = SieveCache<Long, String>(64)

/** Returns locally downloaded archive size or previously cached size for Wnacg album [gid], without network calls. */
private fun cachedOrLocalWnacgSize(gid: Long): String? {
    localWnacgArchiveSize(gid)?.let { return FileUtils.humanReadableByteCount(it) }
    return synchronized(wnacgSizeCache) { wnacgSizeCache[-gid] }
}

private fun localWnacgArchiveSize(gid: Long): Long? {
    val archive: Path = DownloadManager.getDownloadInfo(gid)?.archiveFile ?: return null
    return archive.metadataOrNull()?.size?.takeIf { it > 0L }
        ?: runCatching { archive.openFileDescriptor("r").use { it.statSize } }.getOrNull()?.takeIf { it > 0L }
}

/**
 * Fork: resolves the display size of Wnacg album [gid] (e.g. "44.2 MiB" when local or <= 8 pages, "≈ 43.8 MiB"
 * when estimated from 8 evenly spaced HTTP HEAD Content-Length probes). Returns null if unavailable.
 */
suspend fun wnacgSize(gid: Long): String? {
    if (!isWnacg(gid)) return null
    val aid = -gid
    localWnacgArchiveSize(gid)?.let { bytes ->
        return FileUtils.humanReadableByteCount(bytes)
    }
    synchronized(wnacgSizeCache) { wnacgSizeCache[aid] }?.let { return it }
    val urls = try {
        Wnacg.images(aid)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        logcat("WnacgSize", e)
        return null
    }
    val indices = wnacgSampleIndices(urls.size, WNACG_SIZE_SAMPLES)
    val lengths = indices.parMap(concurrency = WNACG_SIZE_CONCURRENCY) { index ->
        runSuspendCatching { Wnacg.imageLength(aid, urls[index]) }.getOrNull()
    }.filterNotNull()
    val formatted = formatWnacgSize(urls.size, lengths) ?: return null
    synchronized(wnacgSizeCache) { wnacgSizeCache[aid] = formatted }
    return formatted
}

internal fun wnacgSampleIndices(total: Int, maxSamples: Int = WNACG_SIZE_SAMPLES): List<Int> {
    if (total <= 0) return emptyList()
    if (total <= maxSamples) return (0 until total).toList()
    return (0 until maxSamples).map { i -> (((i + 0.5) / maxSamples) * total).toInt().coerceIn(0, total - 1) }.distinct()
}

internal fun formatWnacgSize(totalPages: Int, sampledLengths: List<Long>): String? {
    if (totalPages <= 0 || sampledLengths.isEmpty()) return null
    val sum = sampledLengths.sum()
    if (sum <= 0L) return null
    return if (sampledLengths.size == totalPages) {
        FileUtils.humanReadableByteCount(sum)
    } else {
        val estimated = (sum.toDouble() / sampledLengths.size * totalPages).toLong().coerceAtLeast(1L)
        "≈ ${FileUtils.humanReadableByteCount(estimated)}"
    }
}

/** All the comments of album [gid], the description of its uploader first when [detail] has it. */
suspend fun wnacgComments(gid: Long, detail: GalleryDetail): GalleryCommentList {
    val description = detail.comments.comments.filter { it.uploader }
    return GalleryCommentList(description + Wnacg.comments(-gid).map { wnacgComment(it) }, hasMore = false)
}

/** Page [index] (from 0) of the previews of album [gid], of [perPage] each. */
suspend fun wnacgPreviewPage(gid: Long, index: Int, perPage: Int): List<GalleryPreview> = wnacgPreviews(Wnacg.thumbnails(-gid, index + 1, perPage))

/**
 * A preview for [position] the pages of the album did not show (a page fewer than it tells): no thumbnail, not to fail
 * the list of the previews.
 */
fun wnacgMissingPreview(position: Int): GalleryPreview = V1GalleryPreview(url = "", position = position, pToken = WNACG_TOKEN)

private fun wnacgPreviews(thumbnails: List<Pair<Int, String>>) = thumbnails.map { (page, url) ->
    // The token marks a preview of the site, see coil/Extensions.kt
    V1GalleryPreview(url = url, position = page - 1, pToken = WNACG_TOKEN)
}

private fun wnacgComment(comment: Wnacg.Comment, uploader: Boolean = false) = GalleryComment(
    id = comment.id,
    score = comment.score,
    editable = false,
    voteUpAble = false,
    voteUpEd = false,
    voteDownAble = false,
    voteDownEd = false,
    uploader = uploader,
    voteState = null,
    time = comment.time,
    user = comment.user,
    comment = comment.text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>"),
    lastEdited = 0,
)
