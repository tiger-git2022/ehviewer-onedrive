package com.hippo.ehviewer.sync

import java.io.File
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Fork: the sharded export of the favorites index ([FavoritesManifest]) kept in [dir]: the manifest last uploaded or
 * taken from another device, the shard files (`shard-<hash>.json.gz`, the names they have on OneDrive) and the
 * [GidShards.Fingerprint] of each shard this device wrote, so an unchanged shard is not written again.
 */
class FavoritesExportCache(private val dir: File, private val json: Json) {
    private val manifestFile = File(dir, MANIFEST_FILE)
    private val fingerprintsFile = File(dir, "fingerprints.json")
    private val fingerprintsSerializer = MapSerializer(String.serializer(), Long.serializer())

    fun manifest(): FavoritesManifest? = runCatching { json.decodeFromString(FavoritesManifest.serializer(), manifestFile.readText()) }.getOrNull()

    fun saveManifest(manifest: FavoritesManifest) = GidShards.writeAtomically(manifestFile, json.encodeToString(FavoritesManifest.serializer(), manifest))

    fun shardFile(hash: String) = File(dir, GidShards.fileName(SHARD_PREFIX, hash))

    fun readShard(hash: String): List<IndexedGallery> = GidShards.readGzip(json, FavoritesShard.serializer(), shardFile(hash)).galleries

    private fun fingerprints(): MutableMap<String, Long> = runCatching { json.decodeFromString(fingerprintsSerializer, fingerprintsFile.readText()) }
        .getOrNull()
        .orEmpty()
        .toMutableMap()

    /**
     * Fork: records fingerprints of shards downloaded by [FavoritesIndexSync.adoptRemote], so the immediately
     * following [build] reuses them instead of re-serializing and re-gzipping every shard.
     */
    fun saveFingerprints(entries: Map<String, Long>) {
        if (entries.isEmpty()) return
        val fingerprints = fingerprints()
        var changed = false
        entries.forEach { (hash, fp) ->
            if (fingerprints[hash] != fp) {
                fingerprints[hash] = fp
                changed = true
            }
        }
        if (changed) {
            GidShards.writeAtomically(fingerprintsFile, json.encodeToString(fingerprintsSerializer, fingerprints))
        }
    }

    /**
     * The manifest of [index]: its galleries in the shard ranges of the last manifest (split and merged as needed),
     * writing only the shards whose content is not in a file yet.
     *
     * Fork: [sortInPlace] sorts [index.galleries] in place when it is already a disposable [MutableList] to avoid a
     * second full copy on large collections; [onProgress] reports each shard; [onEachShard] runs before every shard
     * for cooperative cancellation and yielding; fingerprints are flushed periodically so an interrupted build does
     * not recompute already-written shards.
     */
    @Suppress("UNCHECKED_CAST")
    fun build(
        index: FavoritesIndex,
        sortInPlace: Boolean = false,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onEachShard: () -> Unit = {},
    ): FavoritesManifest {
        // Fork: stable sort + in-place dedup avoids a HashSet<Long> and extra list copy on large collections
        val sorted: MutableList<IndexedGallery> = if (sortInPlace && index.galleries is MutableList<*>) {
            index.galleries as MutableList<IndexedGallery>
        } else {
            ArrayList(index.galleries)
        }
        sorted.sortBy { it.gid }
        var write = 0
        for (read in sorted.indices) {
            val item = sorted[read]
            if (write == 0 || sorted[write - 1].gid != item.gid) {
                if (write != read) sorted[write] = item
                write++
            }
        }
        if (write < sorted.size) sorted.subList(write, sorted.size).clear()
        val gids = LongArray(sorted.size) { sorted[it].gid }
        val ranges = GidShards.split(gids, manifest()?.shards?.map { it.minGid }.orEmpty())
        val fingerprints = fingerprints()
        val byFingerprint = HashMap<Long, String>(fingerprints.size * 2)
        fingerprints.forEach { (hash, fp) -> byFingerprint[fp] = hash }
        val total = ranges.size
        onProgress(0, total)
        var dirtyFingerprints = 0
        val shards = ArrayList<ManifestShard>(total)
        for ((i, range) in ranges.withIndex()) {
            onEachShard()
            val galleries = sorted.subList(range.from, range.to)
            val fingerprint = fingerprintOf(galleries)
            val known = byFingerprint[fingerprint]?.takeIf { shardFile(it).let { f -> f.exists() && f.length() > 0L } }
            val hash: String
            val size: Long
            if (known != null) {
                hash = known
                size = shardFile(known).length()
            } else {
                val hashed = GidShards.writeHashed(json, FavoritesShard.serializer(), FavoritesShard(galleries = galleries), dir, SHARD_PREFIX)
                hash = hashed.hash
                size = hashed.size
                fingerprints[hash] = fingerprint
                byFingerprint[fingerprint] = hash
                if (++dirtyFingerprints >= FINGERPRINT_FLUSH_INTERVAL) {
                    GidShards.writeAtomically(fingerprintsFile, json.encodeToString(fingerprintsSerializer, fingerprints))
                    dirtyFingerprints = 0
                }
            }
            if (galleries.isNotEmpty()) {
                shards += ManifestShard(hash = hash, minGid = range.minGid, count = galleries.size, size = size)
            }
            onProgress(i + 1, total)
        }
        val listed = shards.mapTo(HashSet(shards.size * 2)) { it.hash }
        val pruned = fingerprints.keys.retainAll { it in listed || shardFile(it).let { f -> f.exists() && f.length() > 0L } }
        if (dirtyFingerprints > 0 || pruned || !fingerprintsFile.exists()) {
            GidShards.writeAtomically(fingerprintsFile, json.encodeToString(fingerprintsSerializer, fingerprints))
        }
        return FavoritesManifest(
            updatedAt = index.updatedAt,
            deviceId = index.deviceId,
            deviceName = index.deviceName,
            ehUserKey = index.ehUserKey,
            cloudUpdatedAt = index.cloudUpdatedAt,
            cloudRefreshedAt = index.cloudRefreshedAt,
            slotNames = index.slotNames,
            count = sorted.size,
            shards = shards,
        )
    }

    /** The index of a [manifest] whose shards are all in files here. */
    fun index(manifest: FavoritesManifest, galleries: List<IndexedGallery> = manifest.shards.flatMap { readShard(it.hash) }) = FavoritesIndex(
        updatedAt = manifest.updatedAt,
        deviceId = manifest.deviceId,
        deviceName = manifest.deviceName,
        ehUserKey = manifest.ehUserKey,
        cloudUpdatedAt = manifest.cloudUpdatedAt,
        cloudRefreshedAt = manifest.cloudRefreshedAt,
        slotNames = manifest.slotNames,
        galleries = galleries,
    )

    /** Deletes the shard files of hashes not in [keep], and files left by an interrupted write. */
    fun cleanUp(keep: Set<String>) {
        dir.listFiles()?.forEach { file ->
            val hash = hashOf(file.name)
            if (hash != null && hash !in keep || file.name.endsWith(".tmp") || file.name.endsWith(".download")) file.delete()
        }
        val fingerprints = fingerprints()
        if (fingerprints.keys.retainAll { it in keep }) {
            GidShards.writeAtomically(fingerprintsFile, json.encodeToString(fingerprintsSerializer, fingerprints))
        }
    }

    fun delete() = dir.deleteRecursively()

    companion object {
        const val MANIFEST_FILE = "manifest.json"
        const val SHARD_PREFIX = "shard-"
        private const val FINGERPRINT_FLUSH_INTERVAL = 8

        private val HASH = Regex("[0-9a-f]{32}")

        /** Content fingerprint of one shard's sorted [galleries]. */
        fun fingerprintOf(galleries: List<IndexedGallery>): Long = GidShards.Fingerprint().apply {
            add(galleries.size)
            galleries.forEach { add(it) }
        }.value

        /** A hash as [GidShards.writeHashed] makes them: nothing else may become part of a file name. */
        fun isValidHash(hash: String) = HASH.matches(hash)

        /** The hash of a shard file name on OneDrive, null for another file. */
        fun hashOf(fileName: String): String? = fileName.takeIf { it.startsWith(SHARD_PREFIX) && it.endsWith(".json.gz") }
            ?.removePrefix(SHARD_PREFIX)
            ?.removeSuffix(".json.gz")
            ?.takeIf(::isValidHash)
    }
}
