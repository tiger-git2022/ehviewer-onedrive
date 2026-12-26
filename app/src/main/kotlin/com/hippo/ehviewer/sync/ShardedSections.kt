package com.hippo.ehviewer.sync

import java.io.File
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Fork: the local favorites and the history are kept on OneDrive in shards by gid range (see [GidShards]) instead of
 * one file each: `ehviewer/v1/<name>.manifest.json` ([SectionManifest]) lists the shards of the category, stored in
 * `ehviewer/v1/<name>/shard-<hash>.json.gz` and named by their content. A change rewrites and uploads only the shards it
 * touches, plus the small manifest; another device downloads only the shards it does not have yet. With one file, every
 * change uploaded the whole list and every other device downloaded it whole.
 *
 * The single file of before (`<name>.json.gz`) is read once, when no manifest is there yet, and then replaced by a stub
 * of format [SHARDED_STUB_VERSION] with no items, which older builds refuse as written by a newer version: they cannot
 * write the old file over and miss the changes.
 */
const val SHARDED_STUB_VERSION = 2

/** A category kept in shards, records keyed by gid. */
class ShardedCategory<R>(
    val category: SyncCategory,
    val serializer: KSerializer<R>,
    val gidOf: (R) -> Long,
    val fingerprintOf: ((List<R>) -> Long)? = null,
) {
    /** `favorites` for `favorites.json.gz`. */
    val name = category.fileName.removeSuffix(".json.gz")

    /** File of the manifest, next to the single files of the other categories. */
    val manifestName = "$name.manifest.json"

    /** Folder of the shards, in the folder of the manifest. */
    val folderName = name

    companion object {
        private fun fingerprintRecords(records: List<SyncGalleryRecord>): Long = GidShards.Fingerprint().apply {
            add(records.size)
            records.forEach { add(it) }
        }.value

        val FAVORITES = ShardedCategory(SyncCategory.FAVORITES, SyncGalleryRecord.serializer(), { it.gid }, ::fingerprintRecords)
        val HISTORY = ShardedCategory(SyncCategory.HISTORY, SyncGalleryRecord.serializer(), { it.gid }, ::fingerprintRecords)

        fun of(category: SyncCategory): ShardedCategory<*>? = when (category) {
            SyncCategory.FAVORITES -> FAVORITES
            SyncCategory.HISTORY -> HISTORY
            else -> null
        }
    }
}

/** `<name>.manifest.json`: the shards of a category, by [ManifestShard.minGid]. */
@Serializable
data class SectionManifest(
    @EncodeDefault
    val version: Int = SYNC_FORMAT_VERSION,
    val updatedAt: Long = 0,
    val deviceId: String = "",
    /** Records of all shards. */
    val count: Int = 0,
    val shards: List<ManifestShard> = emptyList(),
) {
    val hashes: Set<String>
        get() = shards.mapTo(HashSet()) { it.hash }
}

/** A shard: the records of a gid range, sorted by gid. No time in it, so the same records always give the same file. */
@Serializable
data class RecordShard<T>(
    @EncodeDefault
    val version: Int = SYNC_FORMAT_VERSION,
    val items: List<T>,
)

/**
 * The shards of a category as last synced, kept in [dir]: the manifest and its shard files. They are the cloud copy the
 * next sync compares with (the baseline of the merge), and the shards a newer manifest still lists are not downloaded
 * again.
 */
class ShardCache<R>(private val dir: File, private val json: Json, private val sharded: ShardedCategory<R>) {
    private val manifestFile = File(dir, MANIFEST_FILE)
    private val fingerprintsFile = File(dir, FINGERPRINTS_FILE)
    private val fingerprintsSerializer = MapSerializer(String.serializer(), Long.serializer())

    fun manifest(): SectionManifest? = runCatching { json.decodeFromString(SectionManifest.serializer(), manifestFile.readText()) }.getOrNull()

    fun saveManifest(manifest: SectionManifest) = GidShards.writeAtomically(manifestFile, json.encodeToString(SectionManifest.serializer(), manifest))

    fun shardFile(hash: String) = File(dir, GidShards.fileName(SHARD_PREFIX, hash))

    /** All shards of [manifest] are here. */
    fun hasAll(manifest: SectionManifest) = manifest.shards.all { shardFile(it.hash).exists() }

    private fun fingerprints(): MutableMap<String, Long> = runCatching { json.decodeFromString(fingerprintsSerializer, fingerprintsFile.readText()) }
        .getOrNull()
        .orEmpty()
        .toMutableMap()

    /** The records of [manifest], read as [serializer] (the records, or only what a baseline needs of them). */
    fun <T> read(manifest: SectionManifest, serializer: KSerializer<T>): List<T> {
        val shardSerializer = RecordShard.serializer(serializer)
        val result = ArrayList<T>(manifest.count)
        manifest.shards.forEach { shard ->
            val file = GidShards.readGzip(json, shardSerializer, shardFile(shard.hash))
            OneDriveSyncMerger.checkVersion(file.version)
            result += file.items
        }
        return result
    }

    fun read(manifest: SectionManifest): List<R> {
        val fpFn = sharded.fingerprintOf ?: return read(manifest, sharded.serializer)
        val shardSerializer = RecordShard.serializer(sharded.serializer)
        val result = ArrayList<R>(manifest.count)
        val fingerprints = fingerprints()
        var dirty = false
        manifest.shards.forEach { shard ->
            val file = GidShards.readGzip(json, shardSerializer, shardFile(shard.hash))
            OneDriveSyncMerger.checkVersion(file.version)
            if (shard.hash !in fingerprints) {
                fingerprints[shard.hash] = fpFn(file.items)
                dirty = true
            }
            result += file.items
        }
        if (dirty) {
            GidShards.writeAtomically(fingerprintsFile, json.encodeToString(fingerprintsSerializer, fingerprints))
        }
        return result
    }

    /**
     * The records of [manifest] when some of its shards are gone for good: those of the shards here, and for the gid
     * ranges of the missing ones the records of [fallback] (the copy last synced, all of its shards here), so a shard
     * deleted by hand does not make the records of every other shard look deleted.
     */
    fun readRecovering(manifest: SectionManifest, fallback: SectionManifest?): List<R> {
        val shards = manifest.shards.sortedBy { it.minGid }
        val result = ArrayList<R>(manifest.count)
        val missing = ArrayList<LongRange>()
        shards.forEachIndexed { i, shard ->
            if (shardFile(shard.hash).exists()) {
                result += read(SectionManifest(shards = listOf(shard)))
            } else {
                val upper = shards.getOrNull(i + 1)?.minGid ?: Long.MAX_VALUE
                missing += shard.minGid until upper
            }
        }
        if (missing.isNotEmpty() && fallback != null) {
            read(fallback).filterTo(result) { record -> missing.any { sharded.gidOf(record) in it } }
        }
        return result.distinctBy(sharded.gidOf).sortedBy(sharded.gidOf)
    }

    /**
     * The manifest of [records] (sorted by gid, one per gid), written in shards here: in the ranges of [bounds] (the min
     * gids of the cloud manifest), so the shards the change does not touch come out the same and need no upload.
     * Fork: caches per-shard content fingerprints so unchanged shards are reused on disk without re-serializing and
     * re-gzipping every shard on every edit.
     */
    fun build(records: List<R>, bounds: List<Long>, updatedAt: Long, deviceId: String): SectionManifest {
        val gids = LongArray(records.size) { sharded.gidOf(records[it]) }
        val shardSerializer = RecordShard.serializer(sharded.serializer)
        val fpFn = sharded.fingerprintOf
        val fingerprints = if (fpFn != null) fingerprints() else null
        val byFingerprint = fingerprints?.let { map ->
            HashMap<Long, String>(map.size * 2).apply { map.forEach { (hash, fp) -> put(fp, hash) } }
        }
        var dirtyFingerprints = false
        val shards = GidShards.split(gids, bounds).filter { it.count > 0 }.map { range ->
            val slice = records.subList(range.from, range.to)
            val fp = fpFn?.invoke(slice)
            val known = if (fp != null && byFingerprint != null) {
                byFingerprint[fp]?.takeIf { shardFile(it).let { f -> f.exists() && f.length() > 0L } }
            } else {
                null
            }
            if (known != null) {
                ManifestShard(hash = known, minGid = range.minGid, count = range.count, size = shardFile(known).length())
            } else {
                val hashed = GidShards.writeHashed(json, shardSerializer, RecordShard(items = slice), dir, SHARD_PREFIX)
                if (fp != null && fingerprints != null && byFingerprint != null) {
                    fingerprints[hashed.hash] = fp
                    byFingerprint[fp] = hashed.hash
                    dirtyFingerprints = true
                }
                ManifestShard(hash = hashed.hash, minGid = range.minGid, count = range.count, size = hashed.size)
            }
        }
        if (fingerprints != null) {
            val listed = shards.mapTo(HashSet(shards.size * 2)) { it.hash }
            val pruned = fingerprints.keys.retainAll { it in listed || shardFile(it).let { f -> f.exists() && f.length() > 0L } }
            if (dirtyFingerprints || pruned || (shards.isNotEmpty() && !fingerprintsFile.exists())) {
                GidShards.writeAtomically(fingerprintsFile, json.encodeToString(fingerprintsSerializer, fingerprints))
            }
        }
        return SectionManifest(updatedAt = updatedAt, deviceId = deviceId, count = records.size, shards = shards)
    }

    /** Deletes the shard files of hashes not in [keep], and files left by an interrupted write. */
    fun cleanUp(keep: Set<String>) {
        dir.listFiles()?.forEach { file ->
            val hash = hashOf(file.name)
            if (hash != null && hash !in keep || file.name.endsWith(".tmp") || file.name.endsWith(".download")) file.delete()
        }
        if (sharded.fingerprintOf != null && fingerprintsFile.exists()) {
            val fingerprints = fingerprints()
            if (fingerprints.keys.retainAll { it in keep }) {
                GidShards.writeAtomically(fingerprintsFile, json.encodeToString(fingerprintsSerializer, fingerprints))
            }
        }
    }

    fun delete() = dir.deleteRecursively()

    companion object {
        const val MANIFEST_FILE = "manifest.json"
        private const val FINGERPRINTS_FILE = "fingerprints.json"
        const val SHARD_PREFIX = "shard-"

        /** The hash of a shard file name, null for another file. Hashes are those of [GidShards.writeHashed]. */
        fun hashOf(fileName: String): String? = fileName.takeIf { it.startsWith(SHARD_PREFIX) && it.endsWith(".json.gz") }
            ?.removePrefix(SHARD_PREFIX)
            ?.removeSuffix(".json.gz")
            ?.takeIf(FavoritesExportCache::isValidHash)
    }
}
