package com.hippo.ehviewer.sync

import java.text.Normalizer

/** Pure functions behind the favorites index, kept apart for unit tests. */
object FavoritesIndexMerger {
    /** The list of the E-Hentai account [userKey]: an empty one if [cloud] belongs to another account. */
    fun forUser(cloud: CloudFavorites, userKey: String?): CloudFavorites = if (cloud.userKey == userKey) {
        cloud
    } else {
        // Titles describe galleries, not the account
        CloudFavorites(userKey = userKey, japaneseTitles = cloud.japaneseTitles, defaultTitles = cloud.defaultTitles, pandaTitles = cloud.pandaTitles)
    }

    /**
     * The slot of a gallery of the "all" favorites page, which names the slot (the title of its posted date) but not
     * its number. [NO_CLOUD_SLOT] if the name is missing or used by several slots.
     */
    fun slotOf(favoriteName: String?, slotNames: List<String>): Int {
        favoriteName ?: return NO_CLOUD_SLOT
        val slot = slotNames.indexOf(favoriteName)
        return if (slot >= 0 && slotNames.lastIndexOf(favoriteName) == slot) slot else NO_CLOUD_SLOT
    }

    /** Keeps the fields [new] does not know (the list pages have no Japanese title). */
    private fun IndexedGallery.updatedWith(new: IndexedGallery) = new.copy(
        token = new.token.ifEmpty { token },
        title = new.title?.takeIf { it.isNotEmpty() } ?: title,
        titleJpn = new.titleJpn ?: titleJpn,
        uploader = new.uploader ?: uploader,
        category = if (new.category != 0) new.category else category,
    )

    /** Fork: true when upserting [incoming] over [existing] leaves every field unchanged. */
    internal fun isNoOpUpdate(existing: IndexedGallery, incoming: IndexedGallery): Boolean = existing.updatedWith(incoming) == existing

    fun upsert(cloud: CloudFavorites, galleries: List<IndexedGallery>, now: Long): CloudFavorites {
        val valid = galleries.filter { it.slot in 0 until CLOUD_SLOT_COUNT }
        if (valid.isEmpty()) return cloud
        // Fork: fast path for small batches (1–50 galleries against 100k+ stored) avoids allocating a 150k LinkedHashMap
        if (valid.size <= cloud.galleries.size / 4) {
            val wanted = HashSet<Long>(valid.size * 2)
            valid.forEach { wanted += it.gid }
            val matched = HashMap<Long, IndexedGallery>(wanted.size * 2)
            cloud.galleries.forEach { if (it.gid in wanted) matched[it.gid] = it }
            val updates = LinkedHashMap<Long, IndexedGallery>(wanted.size * 2)
            var changed = false
            valid.forEach { new ->
                val old = if (updates.containsKey(new.gid)) updates[new.gid] else matched[new.gid]
                val merged = old?.updatedWith(new) ?: new
                if (merged != old) {
                    updates[new.gid] = merged
                    changed = true
                }
            }
            if (!changed) return cloud
            val result = ArrayList<IndexedGallery>(cloud.galleries.size + updates.size)
            val emitted = HashSet<Long>(updates.size * 2)
            cloud.galleries.forEach { gallery ->
                val updated = updates[gallery.gid]
                if (updated != null) {
                    if (emitted.add(gallery.gid)) result += updated
                } else {
                    result += gallery
                }
            }
            updates.forEach { (gid, merged) ->
                if (gid !in matched) result += merged
            }
            return cloud.copy(updatedAt = now, galleries = result)
        }
        val byGid = cloud.galleries.associateByTo(LinkedHashMap()) { it.gid }
        var changed = false
        valid.forEach { new ->
            val old = byGid[new.gid]
            val merged = old?.updatedWith(new) ?: new
            if (merged != old) {
                byGid[new.gid] = merged
                changed = true
            }
        }
        return if (changed) cloud.copy(updatedAt = now, galleries = byGid.values.toList()) else cloud
    }

    /** Moves known galleries to [slot]; unknown ones are left to the next refresh. */
    fun move(cloud: CloudFavorites, gids: Collection<Long>, slot: Int, now: Long): CloudFavorites {
        if (slot !in 0 until CLOUD_SLOT_COUNT) return remove(cloud, gids, now)
        val set = gids.toHashSet()
        var changed = false
        val galleries = cloud.galleries.map {
            if (it.gid in set && it.slot != slot) {
                changed = true
                it.copy(slot = slot)
            } else {
                it
            }
        }
        return if (changed) cloud.copy(updatedAt = now, galleries = galleries) else cloud
    }

    fun remove(cloud: CloudFavorites, gids: Collection<Long>, now: Long): CloudFavorites {
        val set = gids.toHashSet()
        val galleries = cloud.galleries.filterNot { it.gid in set }
        return if (galleries.size != cloud.galleries.size) cloud.copy(updatedAt = now, galleries = galleries) else cloud
    }

    fun withSlotNames(cloud: CloudFavorites, slotNames: List<String>, now: Long): CloudFavorites = if (slotNames.size == CLOUD_SLOT_COUNT && slotNames != cloud.slotNames) {
        cloud.copy(updatedAt = now, slotNames = slotNames)
    } else {
        cloud
    }

    /** Result of a full refresh: [galleries] replace the known list, the Japanese titles already known are kept. */
    fun replaceAll(cloud: CloudFavorites, galleries: List<IndexedGallery>, slotNames: List<String>, now: Long): CloudFavorites {
        val old = cloud.galleries.associateBy { it.gid }
        val merged = galleries.filter { it.slot in 0 until CLOUD_SLOT_COUNT }
            .distinctBy { it.gid }
            .map { new -> old[new.gid]?.updatedWith(new) ?: new }
        val names = slotNames.takeIf { it.size == CLOUD_SLOT_COUNT } ?: cloud.slotNames
        return cloud.copy(updatedAt = now, refreshedAt = now, slotNames = names, galleries = merged)
    }

    /** Galleries of a favorites page the known list does not have in that slot: favorites added on the website. */
    fun newGalleries(cloud: CloudFavorites, galleries: List<IndexedGallery>): List<IndexedGallery> {
        val valid = galleries.filter { it.slot in 0 until CLOUD_SLOT_COUNT }
        if (valid.isEmpty()) return emptyList()
        // Fork: only index gids present on the page (~25–50) instead of allocating a 150k map
        val wanted = valid.mapTo(HashSet(valid.size * 2)) { it.gid }
        val known = HashMap<Long, Int>(wanted.size * 2)
        cloud.galleries.forEach { if (it.gid in wanted) known[it.gid] = it.slot }
        return valid.filter { known[it.gid] != it.slot }
    }

    /** Galleries added, removed or moved to another slot between [before] and [after]. */
    fun changedGids(before: CloudFavorites, after: CloudFavorites): Set<Long> {
        if (before.galleries === after.galleries) return emptySet()
        val old = before.galleries.associate { it.gid to it.slot }
        val new = after.galleries.associate { it.gid to it.slot }
        return (old.keys + new.keys).filterTo(HashSet()) { old[it] != new[it] }
    }

    /**
     * An unfinished refresh going on with the slot [counts] E-Hentai shows now: from the first slot of the refresh
     * already read (or being read) whose count changed since, the slots are read again and their galleries dropped.
     */
    fun resumeCheckpoint(checkpoint: CloudRefreshCheckpoint, counts: List<Int>): CloudRefreshCheckpoint {
        val changed = checkpoint.slots.filter { it <= checkpoint.slot }.firstOrNull { slot ->
            checkpoint.counts.getOrNull(slot) != counts.getOrNull(slot)
        } ?: return checkpoint.copy(counts = counts)
        return checkpoint.copy(
            slot = changed,
            next = null,
            galleries = checkpoint.galleries.filter { it.slot < changed },
            counts = counts,
            // Fork: the pages of those galleries
            marks = checkpoint.marks.filter { it.slot < changed },
        )
    }

    /**
     * The galleries of refresh pages as they are now: moved to the slot the user [intended] or dropped when removed,
     * and dropped when [touched] otherwise (the known list is right about them).
     */
    private fun correctedPages(galleries: List<IndexedGallery>, touched: Set<Long>, intended: Map<Long, Int>) = galleries.mapNotNull { gallery ->
        val slot = intended[gallery.gid]
        when {
            slot != null -> gallery.copy(slot = slot).takeIf { slot in 0 until CLOUD_SLOT_COUNT }
            gallery.gid in touched -> null
            else -> gallery
        }
    }

    /** Pages of an unfinished refresh: their galleries are added to the known list, corrected by the user's changes. */
    fun withRefreshPages(
        cloud: CloudFavorites,
        galleries: List<IndexedGallery>,
        touched: Set<Long>,
        now: Long,
        intended: Map<Long, Int> = emptyMap(),
    ): CloudFavorites = upsert(cloud, correctedPages(galleries, touched, intended), now)

    /**
     * End of a refresh: the pages read replace the known galleries of the [slots] read, the other slots keep theirs.
     * Galleries changed in the app meanwhile keep their known state ([touched]) or take the slot the user put them in
     * ([intended]).
     */
    fun completeRefresh(
        cloud: CloudFavorites,
        galleries: List<IndexedGallery>,
        touched: Set<Long>,
        slotNames: List<String>,
        now: Long,
        intended: Map<Long, Int> = emptyMap(),
        slots: Collection<Int> = ALL_CLOUD_SLOTS,
    ): CloudFavorites {
        val read = slots.toHashSet()
        val pages = correctedPages(galleries, touched, intended)
        val pageGids = pages.mapTo(HashSet()) { it.gid }
        val kept = cloud.galleries.filter { it.gid in touched || it.gid in intended || it.slot !in read && it.gid !in pageGids }
        return replaceAll(cloud, pages + kept, slotNames, now)
    }

    /**
     * Adds the titles looked up: Japanese ones and [defaults] (gid -> title, empty if the gallery has none), see
     * [CloudFavorites.defaultTitles].
     */
    fun withJapaneseTitles(cloud: CloudFavorites, titles: Map<Long, String>, defaults: Map<Long, String> = emptyMap()): CloudFavorites {
        val added = if (titles.isEmpty()) emptyMap() else titles.filter { (gid, title) -> cloud.japaneseTitles[gid] != title }
        val addedDefaults = if (defaults.isEmpty()) emptyMap() else defaults.filter { (gid, title) -> cloud.defaultTitles[gid] != title }
        if (added.isEmpty() && addedDefaults.isEmpty()) return cloud
        return cloud.copy(
            japaneseTitles = if (added.isEmpty()) cloud.japaneseTitles else cloud.japaneseTitles + added,
            defaultTitles = if (addedDefaults.isEmpty()) cloud.defaultTitles else cloud.defaultTitles + addedDefaults,
        )
    }

    /**
     * Galleries of [index] whose Japanese title is still unknown, or (with [defaultTitles]) a cloud favorite whose
     * default title is, at most [limit]: the local favorites, then the cloud slots in turn, so the newest favorites of
     * every slot come first. A local favorite has its default title from the database.
     */
    fun missingJapaneseTitles(
        index: FavoritesIndex,
        limit: Int,
        defaultTitles: Map<Long, String>? = null,
        fromEnd: Boolean = false,
    ): List<IndexedGallery> {
        val missing = index.galleries.filter { it.titleJpn == null || defaultTitles != null && !it.local && it.gid !in defaultTitles }
        val (local, cloud) = missing.partition { it.local || it.slot !in 0 until CLOUD_SLOT_COUNT }
        return orderMissingJapaneseTitles(local, cloud, limit, fromEnd)
    }

    /**
     * Fork: same result as `missingJapaneseTitles(buildIndex(local, cloud, ...), limit, cloud.defaultTitles, fromEnd)`,
     * without materializing a full 100k-entry [FavoritesIndex] copy when most titles are already known.
     */
    fun missingJapaneseTitles(
        local: List<IndexedGallery>,
        cloud: CloudFavorites,
        limit: Int,
        fromEnd: Boolean = false,
    ): List<IndexedGallery> {
        if (limit <= 0) return emptyList()
        val localGids = HashSet<Long>(local.size * 2)
        val localCandidates = ArrayList<IndexedGallery>()
        local.forEach { gallery ->
            if (!localGids.add(gallery.gid)) return@forEach
            // Consistent with stillMissing(): once japaneseTitles holds an entry (including "" for removed galleries),
            // this local favorite does not need another API lookup.
            if (gallery.titleJpn == null && gallery.gid !in cloud.japaneseTitles) localCandidates += gallery
        }
        val cloudByGid = if (localCandidates.isEmpty()) {
            emptyMap()
        } else {
            val wanted = localCandidates.mapTo(HashSet(localCandidates.size * 2)) { it.gid }
            HashMap<Long, IndexedGallery>(wanted.size * 2).apply {
                cloud.galleries.forEach { if (it.gid in wanted) put(it.gid, it) }
            }
        }
        val missingLocal = ArrayList<IndexedGallery>()
        localCandidates.forEach { gallery ->
            val inCloud = cloudByGid[gallery.gid]
            val merged = inCloud?.updatedWith(gallery)?.copy(slot = inCloud.slot) ?: gallery.copy(slot = NO_CLOUD_SLOT)
            val resolved = merged.copy(local = true).withTitles(cloud)
            if (resolved.titleJpn == null) missingLocal += resolved
        }
        if (missingLocal.size >= limit) return missingLocal.take(limit)
        val missingCloud = ArrayList<IndexedGallery>()
        cloud.galleries.forEach { gallery ->
            if (gallery.gid in localGids) return@forEach
            val hasDefault = gallery.gid in cloud.defaultTitles
            if (hasDefault && (gallery.titleJpn != null || gallery.gid in cloud.japaneseTitles)) return@forEach
            val resolved = gallery.copy(local = false).withTitles(cloud)
            if (resolved.titleJpn == null || !hasDefault) {
                if (resolved.slot in 0 until CLOUD_SLOT_COUNT) {
                    missingCloud += resolved
                } else {
                    missingLocal += resolved
                }
            }
        }
        return orderMissingJapaneseTitles(missingLocal, missingCloud, limit, fromEnd)
    }

    private fun orderMissingJapaneseTitles(
        local: List<IndexedGallery>,
        cloud: List<IndexedGallery>,
        limit: Int,
        fromEnd: Boolean,
    ): List<IndexedGallery> {
        if (local.size >= limit) return local.take(limit)
        if (cloud.isEmpty()) return local
        // Fork: order missing cloud titles by contiguous GID (newest/highest GIDs first when fromEnd=false, oldest/lowest
        // GIDs first when fromEnd=true so two devices meet in the middle without colliding). Looking up 100 titles now
        // touches ~1 GID shard instead of scattering edits across 60+ shards on every upload.
        val ordered = if (fromEnd) cloud.sortedBy { it.gid } else cloud.sortedByDescending { it.gid }
        val remaining = limit - local.size
        return if (local.isEmpty()) ordered.take(remaining) else local + ordered.take(remaining)
    }

    /** [galleries] whose titles [cloud] still lacks: another device may have looked them up meanwhile. */
    fun stillMissing(galleries: List<IndexedGallery>, cloud: CloudFavorites): List<IndexedGallery> = galleries.filter {
        it.titleJpn == null && it.gid !in cloud.japaneseTitles || !it.local && it.gid !in cloud.defaultTitles
    }

    /**
     * Takes the titles another device looked up and this one lacks, whichever list is newer and whatever the account:
     * titles describe galleries. Its Japanese titles, and both titles of the galleries it marks as looked up.
     */
    fun withRemoteTitles(cloud: CloudFavorites, remote: FavoritesIndex): CloudFavorites {
        val titles = HashMap<Long, String>()
        val defaults = HashMap<Long, String>()
        remote.galleries.forEach { gallery ->
            val jpn = gallery.titleJpn
            if (jpn != null && gallery.gid !in cloud.japaneseTitles) titles[gallery.gid] = jpn
            if (gallery.titlesLookedUp && gallery.gid !in cloud.defaultTitles) defaults[gallery.gid] = gallery.title.orEmpty()
        }
        if (titles.isEmpty() && defaults.isEmpty()) return cloud
        return cloud.copy(
            japaneseTitles = if (titles.isEmpty()) cloud.japaneseTitles else cloud.japaneseTitles + titles,
            defaultTitles = if (defaults.isEmpty()) cloud.defaultTitles else cloud.defaultTitles + defaults,
        )
    }

    /**
     * Slots to read again page by page: all of them when the list was never read completely, otherwise the slots
     * whose count shown by E-Hentai differs from the known list (favorites removed or moved on the website).
     */
    fun slotsToRefresh(cloud: CloudFavorites, counts: List<Int>): List<Int> = slotsToRefresh(cloud.refreshedAt, cloud.countBySlot(), counts)

    /** Fork: [slotsToRefresh] using precomputed [knownCounts] so unchanged checks avoid reloading 150k galleries. */
    fun slotsToRefresh(refreshedAt: Long, knownCounts: List<Int>, counts: List<Int>): List<Int> {
        if (refreshedAt == 0L) return ALL_CLOUD_SLOTS
        if (counts.size != CLOUD_SLOT_COUNT || knownCounts.size != CLOUD_SLOT_COUNT) return emptyList()
        return ALL_CLOUD_SLOTS.filter { counts[it] != knownCounts[it] }
    }

    /** The cloud part another device uploaded, if it is newer than the copy of this device. */
    fun adopt(cloud: CloudFavorites, remote: FavoritesIndex): CloudFavorites {
        if (remote.cloudUpdatedAt <= cloud.updatedAt) return cloud
        // Another E-Hentai account, or none
        if (remote.ehUserKey == null || remote.ehUserKey != cloud.userKey) return cloud
        // Fork: single index map gives both position and old gallery, halving peak memory on 100k+ favorites
        val oldIndex = HashMap<Long, Int>(cloud.galleries.size * 2)
        cloud.galleries.forEachIndexed { i, gallery -> oldIndex[gallery.gid] = i }
        // Fork: the shards list galleries by gid. Known ones keep their place in the list, new ones follow, the
        // newest galleries first, as new favorites are added at the end
        val galleries = ArrayList<IndexedGallery>(remote.galleries.size)
        var mergedTitles: HashMap<Long, String>? = null
        remote.galleries.forEach { new ->
            val jpn = new.titleJpn
            if (jpn != null && cloud.japaneseTitles[new.gid] != jpn) {
                (mergedTitles ?: HashMap(cloud.japaneseTitles).also { mergedTitles = it })[new.gid] = jpn
            }
            if (new.slot in 0 until CLOUD_SLOT_COUNT) {
                val gallery = new.copy(local = false)
                val prev = oldIndex[gallery.gid]?.let { cloud.galleries[it] }
                galleries += prev?.updatedWith(gallery) ?: gallery
            }
        }
        galleries.sortWith(compareBy({ oldIndex[it.gid] ?: Int.MAX_VALUE }, { -it.gid }))
        return CloudFavorites(
            userKey = cloud.userKey,
            updatedAt = remote.cloudUpdatedAt,
            refreshedAt = maxOf(cloud.refreshedAt, remote.cloudRefreshedAt),
            // Fork: what this device read itself
            fullReadAt = cloud.fullReadAt,
            fullReadCount = cloud.fullReadCount,
            slotNames = remote.slotNames.takeIf { it.size == CLOUD_SLOT_COUNT } ?: cloud.slotNames,
            galleries = galleries,
            japaneseTitles = mergedTitles ?: cloud.japaneseTitles,
            defaultTitles = cloud.defaultTitles,
            pandaTitles = cloud.pandaTitles,
        )
    }

    private fun IndexedGallery.withTitles(cloud: CloudFavorites): IndexedGallery {
        val withJpn = if (titleJpn.isNullOrEmpty()) copy(titleJpn = cloud.japaneseTitles[gid] ?: titleJpn) else this
        val default = cloud.defaultTitles[gid] ?: return withJpn
        if (default.isNotEmpty()) return withDefaultTitle(withJpn, default).copy(titlesLookedUp = true)
        // None from the API (removed galleries, a few): the one of its archived raw copy, if found. The empty
        // Japanese title only says the API had nothing, the list title stays as the Japanese one
        val panda = cloud.pandaTitles[gid]?.takeIf { it.isNotEmpty() } ?: return withJpn
        // Fork: when panda matches the existing title, keep withJpn (preserving titleJpn = "") instead of clearing
        // titleJpn back to null and re-triggering endless "0 of N titles" lookups.
        if (panda == withJpn.title) return withJpn
        return withDefaultTitle(withJpn.copy(titleJpn = withJpn.titleJpn?.ifEmpty { null }), panda)
    }

    /**
     * One entry per gallery: the local favorites, then the cloud favorites that are not local ones. Japanese titles
     * come from the gallery or from the titles looked up; titles of galleries no longer listed are dropped.
     */
    fun buildIndex(local: List<IndexedGallery>, cloud: CloudFavorites, deviceId: String, deviceName: String, now: Long): FavoritesIndex {
        // Fork: only index cloud galleries that overlap with local favorites instead of allocating a 100k map
        val localGids = HashSet<Long>(local.size * 2)
        local.forEach { localGids += it.gid }
        val cloudByGid = if (localGids.isEmpty()) {
            emptyMap()
        } else {
            HashMap<Long, IndexedGallery>(minOf(localGids.size, cloud.galleries.size) * 2).apply {
                cloud.galleries.forEach { if (it.gid in localGids) put(it.gid, it) }
            }
        }
        val seenLocal = HashSet<Long>(localGids.size * 2)
        val galleries = ArrayList<IndexedGallery>(localGids.size + cloud.galleries.size).apply {
            local.forEach { gallery ->
                if (!seenLocal.add(gallery.gid)) return@forEach
                val inCloud = cloudByGid[gallery.gid]
                val merged = inCloud?.updatedWith(gallery)?.copy(slot = inCloud.slot) ?: gallery.copy(slot = NO_CLOUD_SLOT)
                add(merged.copy(local = true).withTitles(cloud))
            }
            cloud.galleries.forEach { if (it.gid !in seenLocal) add(it.copy(local = false).withTitles(cloud)) }
        }
        return FavoritesIndex(
            updatedAt = now,
            deviceId = deviceId,
            deviceName = deviceName,
            ehUserKey = cloud.userKey,
            cloudUpdatedAt = cloud.updatedAt,
            cloudRefreshedAt = cloud.refreshedAt,
            slotNames = cloud.slotNames,
            galleries = galleries,
        )
    }

    /** Drops the looked up titles of galleries the index no longer lists. */
    fun pruneTitles(cloud: CloudFavorites, index: FavoritesIndex): CloudFavorites {
        if (cloud.japaneseTitles.isEmpty() && cloud.defaultTitles.isEmpty() && cloud.pandaTitles.isEmpty()) return cloud
        return pruneTitles(cloud, index.galleries.mapTo(HashSet(index.galleries.size * 2)) { it.gid })
    }

    /** Fork: drops looked up titles whose gid is not in [keepGids], with a zero-allocation fast path when nothing is stale. */
    fun pruneTitles(cloud: CloudFavorites, keepGids: Set<Long>): CloudFavorites {
        val jpnClean = cloud.japaneseTitles.keys.all { it in keepGids }
        val defaultClean = cloud.defaultTitles.keys.all { it in keepGids }
        val pandaClean = cloud.pandaTitles.keys.all { it in keepGids }
        if (jpnClean && defaultClean && pandaClean) return cloud
        return cloud.copy(
            japaneseTitles = if (jpnClean) cloud.japaneseTitles else cloud.japaneseTitles.filterKeys { it in keepGids },
            defaultTitles = if (defaultClean) cloud.defaultTitles else cloud.defaultTitles.filterKeys { it in keepGids },
            pandaTitles = if (pandaClean) cloud.pandaTitles else cloud.pandaTitles.filterKeys { it in keepGids },
        )
    }

    /** Fork: gids the API had no titles for and panda.chaika.moe was not asked about yet. */
    fun pendingPandaGids(cloud: CloudFavorites): Set<Long> {
        val gids = HashSet<Long>()
        cloud.defaultTitles.forEach { (gid, title) ->
            if (title.isEmpty() && gid !in cloud.pandaTitles) gids += gid
        }
        return gids
    }

    /** Galleries of [index] the API had no titles for and panda.chaika.moe was not asked about yet. */
    fun missingPandaTitles(index: FavoritesIndex, cloud: CloudFavorites): List<IndexedGallery> = index.galleries.filter {
        cloud.defaultTitles[it.gid] == "" && it.gid !in cloud.pandaTitles && !pandaQuery(it).isNullOrEmpty()
    }

    /**
     * Fork: same result as `missingPandaTitles(buildIndex(local, cloud, ...), cloud)` without building the full index.
     * Callers can check [pendingPandaGids] first to skip reading local favorites from the database altogether.
     */
    fun missingPandaTitles(local: List<IndexedGallery>, cloud: CloudFavorites, candidates: Set<Long> = pendingPandaGids(cloud)): List<IndexedGallery> {
        if (candidates.isEmpty()) return emptyList()
        val cloudCandidates = HashMap<Long, IndexedGallery>(candidates.size * 2)
        cloud.galleries.forEach { if (it.gid in candidates) cloudCandidates[it.gid] = it }
        val seenLocal = HashSet<Long>()
        val result = ArrayList<IndexedGallery>()
        local.forEach { gallery ->
            if (gallery.gid !in candidates || !seenLocal.add(gallery.gid)) return@forEach
            val inCloud = cloudCandidates[gallery.gid]
            val merged = inCloud?.updatedWith(gallery)?.copy(slot = inCloud.slot) ?: gallery.copy(slot = NO_CLOUD_SLOT)
            val resolved = merged.copy(local = true).withTitles(cloud)
            if (!pandaQuery(resolved).isNullOrEmpty()) result += resolved
        }
        cloud.galleries.forEach { gallery ->
            if (gallery.gid !in candidates || gallery.gid in seenLocal) return@forEach
            val resolved = gallery.copy(local = false).withTitles(cloud)
            if (!pandaQuery(resolved).isNullOrEmpty()) result += resolved
        }
        return result
    }

    /** The core of the Japanese title of [gallery] to search panda.chaika.moe with, its bracket groups removed. */
    fun pandaQuery(gallery: IndexedGallery): String? {
        val title = gallery.titleJpn?.takeIf { it.isNotEmpty() } ?: gallery.title ?: return null
        return coreTitle(title).takeIf { compact(it).length >= MIN_PANDA_TITLE }
    }

    /**
     * The default title of the archive among [archives] (default title to Japanese title) whose Japanese title is the
     * one of [gallery], "" if none is. Square bracket groups (circle, translators, language: the raw copy of a
     * translation has others), a leading event group, spaces and punctuation aside; other round brackets ("(前編)",
     * "(後編)") must agree.
     */
    fun pandaDefaultTitle(gallery: IndexedGallery, archives: List<Pair<String?, String?>>): String {
        val wanted = matchKey(gallery.titleJpn?.takeIf { it.isNotEmpty() } ?: gallery.title.orEmpty())
        if (wanted.isEmpty()) return ""
        return archives.firstOrNull { (title, titleJpn) ->
            !title.isNullOrBlank() && titleJpn?.let { matchKey(it) } == wanted
        }?.first.orEmpty()
    }

    /** Adds the titles found on panda.chaika.moe (gid -> title, empty if none). */
    fun withPandaTitles(cloud: CloudFavorites, titles: Map<Long, String>): CloudFavorites {
        val added = titles.filter { (gid, title) -> cloud.pandaTitles[gid] != title }
        return if (added.isEmpty()) cloud else cloud.copy(pandaTitles = cloud.pandaTitles + added)
    }

    private const val MIN_PANDA_TITLE = 4
    private val BRACKET_GROUPS = Regex("""\[[^\]]*\]|\([^)]*\)|【[^】]*】|（[^）]*）|\{[^}]*\}|［[^］]*］""")

    private fun coreTitle(title: String): String {
        val first = title.substringBefore('|')
        return first.replace(BRACKET_GROUPS, " ").trim().ifEmpty { first.trim() }
    }

    private val SQUARE_GROUPS = Regex("""\[[^\]]*\]|【[^】]*】|［[^］]*］""")

    // An event: "(C102)", "(COMIC1☆23)", "(紅楼夢19)" all have a number, "(前編)" has none and stays
    private val LEADING_ROUND_GROUPS = Regex("""^\s*(?:\([^)]*\d[^)]*\)|（[^）]*\d[^）]*）)\s*""")

    private fun matchKey(title: String) = compact(title.substringBefore('|').replace(LEADING_ROUND_GROUPS, "").replace(SQUARE_GROUPS, " "))

    private fun compact(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().filter { it.isLetterOrDigit() }

    /**
     * [gallery] listing [default] as its title, the one it had moving to the Japanese title when that is unknown: the
     * list pages of an account showing Japanese titles give only those, the index then has both.
     */
    fun withDefaultTitle(gallery: IndexedGallery, default: String?): IndexedGallery {
        if (default.isNullOrEmpty() || default == gallery.title) return gallery
        // Empty: the API said it has no Japanese title, the one the list showed is not one (renamed since, for one)
        val jpn = gallery.titleJpn ?: gallery.title
        return gallery.copy(title = default, titleJpn = jpn.orEmpty())
    }
}
