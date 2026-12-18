package com.hippo.ehviewer.sync

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.annotation.StringRes
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.ehviewer.core.data.model.asEntity
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryDetail
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.anthology.isAnthologyChapter
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.client.data.FavListUrlBuilder
import com.hippo.ehviewer.client.exception.CloudflareBypassException
import com.hippo.ehviewer.client.exception.FatalException
import com.hippo.ehviewer.client.exception.GalleryUnavailableException
import com.hippo.ehviewer.client.exception.InsufficientGpException
import com.hippo.ehviewer.client.exception.IpBannedException
import com.hippo.ehviewer.client.exception.NotLoggedInException
import com.hippo.ehviewer.client.exception.QuotaExceededException
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.DownloadService
import com.hippo.ehviewer.restore.restoredDetail
import com.hippo.ehviewer.spider.downloadDirname
import com.hippo.ehviewer.todownload.ToDownload
import com.hippo.ehviewer.util.displayString
import com.hippo.ehviewer.wnacg.isWnacg
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import splitties.init.appCtx
import splitties.systemservices.connectivityManager

/** Fork: stage of the auto-download pipeline where a failure occurred, shown to the user. */
enum class AutoDownloadIssueStage(@StringRes val labelRes: Int) {
    CHECK_FAVORITES(R.string.onedrive_sync_auto_download_stage_check),
    FETCH_GALLERY(R.string.onedrive_sync_auto_download_stage_fetch),
    SYNC_ONEDRIVE(R.string.onedrive_sync_auto_download_stage_sync),
    DOWNLOAD(R.string.onedrive_sync_auto_download_stage_download),
}

/** Fork: latest user-visible failure of [AutoDownload], cleared once the stage succeeds or dismissed. */
data class AutoDownloadIssue(
    val stage: AutoDownloadIssueStage,
    val message: String,
    val time: Long = System.currentTimeMillis(),
)

/**
 * Fork: adds the galleries that newly appear in the cloud favorites slots chosen on this device (see
 * [OneDriveSyncState.autoDownloadSlots]) to the download list, once each. Those in a slot when it is chosen are left
 * alone, and so is a gallery moved between chosen slots. A gallery updated on E-Hentai moves to its new version there,
 * which is added like any new one. Each slot can have its own download label (see
 * [OneDriveSyncState.autoDownloadLabels]).
 *
 * A gallery whose details could not be read (no network or API blocked on a proxy node) first falls back to reading
 * its gallery detail page, and if still failing is tried again when the network is back, when the app comes to the
 * front and with every sync, not only with the next change of the list. One listed while Android did not let the app
 * start a download from the background is started once it can, and a download that failed is started again when the
 * network is back, a few times (see [AutoDownloadRetry]).
 *
 * Fork: 「待下载」 (see [ToDownload]) works the same, as the slot [TO_DOWNLOAD_SLOT]: galleries put in on any device are
 * added here, with a state of their own ([queueFile]).
 */
object AutoDownload {
    /** The slot of 「待下载」 in [OneDriveSyncState.autoDownloadSlots] and [OneDriveSyncState.autoDownloadLabels]. */
    const val TO_DOWNLOAD_SLOT = FavListUrlBuilder.FAV_CAT_TO_DOWNLOAD

    private const val TAG = "AutoDownload"
    private val file get() = File(appCtx.filesDir, "auto_download.json")
    private val queueFile get() = File(appCtx.filesDir, "auto_download_queue.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mutex = Mutex()

    private val mutableIssue = MutableStateFlow<AutoDownloadIssue?>(null)

    /** Fork: active failure shown in the in-app banner, null when healthy or dismissed. */
    val issue: StateFlow<AutoDownloadIssue?> = mutableIssue.asStateFlow()

    @Serializable
    private data class State(
        /** [CloudFavorites.userKey] of the account the galleries belong to. */
        val userKey: String,
        val slots: Set<Int>,
        /** Galleries of [slots] not to add: there when their slot was chosen, or added once already. */
        val handled: Set<Long>,
        /** Added to the downloads but not started, see [AutoDownloadRetry]. */
        val unstarted: Set<Long> = emptySet(),
        /** Added and started, not finished yet, with the times a failed download was started again. */
        val running: Map<Long, Int> = emptyMap(),
        /** Fork: of 「待下载」, the mark (time put in) of each of [handled]: put in again later, it is new. */
        val marks: Map<Long, Long> = emptyMap(),
    )

    /**
     * The galleries of the list may not all be handled: a check failed (no network), or none ran yet in this process
     * (one of a process killed before may have failed). The next [retry] checks the whole list then.
     */
    @Volatile
    private var checkDue = true

    /** The same as [checkDue], for 「待下载」. */
    @Volatile
    private var queueDue = true

    /**
     * Tracked downloads started, or seen waiting or downloading, in this process: one of them found not started was
     * stopped by the user. Not started without being here, it was cut off when the process ended, see [AutoDownloadRetry].
     */
    private val activeHere: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** The network worked at the last change, see [init]. */
    @Volatile
    private var online = false

    /**
     * The slots whose new galleries are added, empty when off. The option shows only while signed in to OneDrive with
     * the favorites index on, so it is off otherwise too: nothing is added that the user cannot stop from there.
     */
    private val slots: Set<Int>
        get() = if (OneDriveSyncState.isSignedIn && OneDriveSyncState.exportFavoritesIndex.value) {
            OneDriveSyncState.parseSlots(OneDriveSyncState.autoDownloadSlots.value)
        } else {
            emptySet()
        }

    /** The cloud favorites slots chosen. */
    private val cloudSlots: Set<Int> get() = slots.filterTo(sortedSetOf()) { it >= 0 }

    /** Galleries put in 「待下载」 are added. */
    private val queueOn: Boolean get() = TO_DOWNLOAD_SLOT in slots

    /** Fork: new galleries of some cloud slots are added, see [FavoritesIndexSync.checkForAutoDownload]. */
    val isOn: Boolean get() = cloudSlots.isNotEmpty()

    /** Fork: 「待下载」 auto-download is enabled. */
    val isQueueOn: Boolean get() = queueOn

    /** Fork: at least one cloud slot or 「待下载」 is enabled for auto-download. */
    val hasAnySlot: Boolean get() = slots.isNotEmpty()

    fun stageFromKey(key: String?): AutoDownloadIssueStage? = key?.let { name ->
        AutoDownloadIssueStage.entries.firstOrNull { it.name == name }
    }

    /** Dismisses the in-app failure banner without forgetting the settings record until the next success. */
    fun dismissIssue() {
        mutableIssue.value = null
    }

    /** Clears the active failure banner and persisted settings error (all stages if [stage] is null). */
    fun clearIssue(stage: AutoDownloadIssueStage? = null) {
        val current = mutableIssue.value
        if (stage == null || current?.stage == stage) {
            mutableIssue.value = null
        }
        scope.launch {
            val savedStage = OneDriveSyncState.autoDownloadErrorStage.value
            if (stage == null || savedStage == null || savedStage == stage.name) {
                if (OneDriveSyncState.autoDownloadError.value != null || savedStage != null || OneDriveSyncState.autoDownloadErrorTime.value != 0L) {
                    OneDriveSyncState.withMutableSnapshot {
                        it[OneDriveSyncState.autoDownloadError] = null
                        it[OneDriveSyncState.autoDownloadErrorStage] = null
                        it[OneDriveSyncState.autoDownloadErrorTime] = 0L
                    }
                }
            }
        }
    }

    /** Records an auto-download failure from [error] so the user knows why auto-download did not start. */
    fun reportIssue(stage: AutoDownloadIssueStage, error: Throwable) {
        if (error is CancellationException) return
        reportIssue(stage, formatError(error))
    }

    /** Records an auto-download failure with a human-readable [message]. */
    fun reportIssue(stage: AutoDownloadIssueStage, message: String) {
        if (!hasAnySlot) return
        val clean = message.trim().ifEmpty { appCtx.getString(R.string.error_unknown) }
        val now = System.currentTimeMillis()
        mutableIssue.value = AutoDownloadIssue(stage = stage, message = clean, time = now)
        scope.launch {
            OneDriveSyncState.withMutableSnapshot {
                it[OneDriveSyncState.autoDownloadError] = clean
                it[OneDriveSyncState.autoDownloadErrorStage] = stage.name
                it[OneDriveSyncState.autoDownloadErrorTime] = now
            }
        }
    }

    /** Fork: user explicitly asked to retry auto-download (from the failure banner or settings). */
    fun retryNow() {
        if (!hasAnySlot) return
        clearIssue()
        checkDue = true
        queueDue = true
        scope.launch {
            if (queueOn && OneDriveSyncState.isSignedIn && (!OneDriveSync.hasCompletedLaunchSync || OneDriveSyncState.lastSyncFailed.value) && !OneDriveSync.running.value) {
                if (OneDriveSync.isNetworkAllowed()) {
                    OneDriveSync.sync(SyncTrigger.LAUNCH)
                } else {
                    reportNetworkUnavailableForSync()
                }
            }
            if (isOn) {
                runCatching { FavoritesIndexSync.checkForAutoDownload(force = true) }.onFailure { logcat(TAG, it) }
            }
            if (queueOn) {
                retryQueue()
            }
        }
    }

    /** Fork: reports why OneDrive sync could not run on launch when 「待下载」 auto-download is enabled. */
    internal fun reportNetworkUnavailableForSync() {
        if (!queueOn) return
        val msg = if (OneDriveSyncState.wifiOnly.value && isOnlineNow()) {
            appCtx.getString(R.string.onedrive_sync_auto_download_wifi_only)
        } else {
            appCtx.getString(R.string.onedrive_sync_auto_download_offline)
        }
        reportIssue(AutoDownloadIssueStage.SYNC_ONEDRIVE, msg)
    }

    /**
     * Fork: [DownloadManager.onFatal] stopped active downloads (e.g. IP ban / 509 / GP). Any tracked auto-download
     * among [stoppedGids] was stopped by the error, not by the user: drop it from [activeHere] so [AutoDownloadRetry]
     * resumes it once the user switches node or returns to the app, and show the reason.
     */
    fun onDownloadFatal(stoppedGids: Collection<Long>, error: FatalException) {
        if (stoppedGids.isEmpty() || !hasAnySlot) return
        val stopped = stoppedGids.toHashSet()
        scope.launch {
            val matched = mutex.withLock {
                val tracked = HashSet<Long>()
                load(file)?.let { tracked += it.running.keys; tracked += it.unstarted }
                load(queueFile)?.let { tracked += it.running.keys; tracked += it.unstarted }
                stopped.filter { it in tracked }
            }
            if (matched.isNotEmpty()) {
                activeHere.removeAll(matched.toSet())
                reportIssue(AutoDownloadIssueStage.DOWNLOAD, error)
            }
        }
    }

    /** Fork: a download finished with [DownloadInfo.STATE_FAILED]; surface the reason if it was auto-downloaded. */
    fun onDownloadFailed(gid: Long, title: String, pageError: String?) {
        if (!hasAnySlot) return
        scope.launch {
            val tracked = mutex.withLock {
                load(file)?.running?.containsKey(gid) == true || load(queueFile)?.running?.containsKey(gid) == true
            }
            if (tracked) {
                val cleanError = pageError?.trim()?.takeIf { it.isNotEmpty() }
                val message = if (cleanError != null) {
                    appCtx.getString(R.string.onedrive_sync_auto_download_item_failed, title, cleanError)
                } else {
                    appCtx.getString(R.string.onedrive_sync_auto_download_item_failed_no_reason, title)
                }
                reportIssue(AutoDownloadIssueStage.DOWNLOAD, message)
            }
        }
    }

    /** Fork: an auto-downloaded gallery finished cleanly; clear any download-stage failure banner. */
    fun onDownloadSucceeded(gid: Long) {
        if (mutableIssue.value?.stage == AutoDownloadIssueStage.DOWNLOAD ||
            OneDriveSyncState.autoDownloadErrorStage.value == AutoDownloadIssueStage.DOWNLOAD.name
        ) {
            scope.launch {
                val tracked = mutex.withLock {
                    load(file)?.running?.containsKey(gid) == true || load(queueFile)?.running?.containsKey(gid) == true
                }
                if (tracked) clearIssue(AutoDownloadIssueStage.DOWNLOAD)
            }
        }
    }

    /** After the cloud favorites list changed, see [FavoritesIndexSync]. */
    fun onCloudFavoritesSaved(cloud: CloudFavorites) {
        if (cloudSlots.isEmpty()) {
            // Off: on again, it starts from then
            if (file.exists()) scope.launch { mutex.withLock { file.delete() } }
            return
        }
        scope.launch { runCatching { check(cloud) }.onFailure { logcat(TAG, it) } }
    }

    /** Called once from [OneDriveSync.init]: when the network is back, what failed is tried again. */
    fun init() {
        online = isOnlineNow()
        runCatching {
            connectivityManager.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        val works = isOnlineNow()
                        val back = works && !online
                        online = works
                        if (back) retry()
                    }

                    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                        val works = capabilities.isUsable()
                        val back = works && !online
                        online = works
                        if (back) retry()
                    }

                    override fun onLost(network: Network) {
                        online = isOnlineNow()
                    }
                },
            )
        }.onFailure { logcat(TAG, it) }
    }

    /**
     * Tries again what did not work: the galleries of a failed check, the downloads not started or failed. Called when
     * the network is back, when the app comes to the front and with every sync, see [FavoritesIndexSync].
     */
    fun retry() {
        retryQueue()
        if (cloudSlots.isEmpty()) return
        scope.launch {
            runCatching {
                if (checkDue) {
                    check(FavoritesIndexSync.cloudFavorites())
                } else {
                    mutex.withLock { load(file)?.let { stored -> resume(stored).let { if (it != stored) save(file, it) } } }
                }
            }.onFailure { logcat(TAG, it) }
        }
    }

    /** Fork: [retry] for 「待下载」 only, also when the app comes to the front, see [OneDriveSync]. */
    fun retryQueue() {
        if (!queueOn) return
        scope.launch {
            runCatching {
                if (queueDue) {
                    checkQueue()
                } else {
                    mutex.withLock { load(queueFile)?.let { stored -> resume(stored).let { if (it != stored) save(queueFile, it) } } }
                }
            }.onFailure { logcat(TAG, it) }
        }
    }

    /** After the option changed: turning it on remembers what the slot holds now. */
    fun onOptionChanged() {
        if (!hasAnySlot) clearIssue()
        scope.launch { runCatching { check(FavoritesIndexSync.cloudFavorites()) }.onFailure { logcat(TAG, it) } }
        scope.launch { runCatching { checkQueue() }.onFailure { logcat(TAG, it) } }
    }

    /** Fork: 「待下载」 changed, on this device or by a sync, see [ToDownload]. */
    fun onToDownloadChanged() {
        if (!queueOn) return
        scope.launch { runCatching { checkQueue() }.onFailure { logcat(TAG, it) } }
    }

    /** A download label renamed to [to], or deleted ([to] null): the slots that used it follow, see [OneDriveSyncState.autoDownloadLabels]. */
    fun onLabelChanged(from: String, to: String?) {
        val labels = OneDriveSyncState.parseSlotLabels(OneDriveSyncState.autoDownloadLabels.value)
        if (from !in labels.values) return
        val updated = if (to == null) labels.filterValues { it != from } else labels.mapValues { (_, label) -> if (label == from) to else label }
        OneDriveSyncState.autoDownloadLabels.value = OneDriveSyncState.encodeStringMap(updated)
    }

    private suspend fun check(cloud: CloudFavorites) = mutex.withLock {
        try {
            val allResolved = checkLocked(cloud)
            checkDue = !allResolved
        } catch (e: CancellationException) {
            checkDue = true
            throw e
        } catch (e: Throwable) {
            // Most often no network: tried again by retry
            checkDue = true
            reportIssue(AutoDownloadIssueStage.FETCH_GALLERY, e)
            throw e
        }
    }

    /** Returns true when all new galleries were resolved (no failed metadata fetches remain). */
    private suspend fun checkLocked(cloud: CloudFavorites): Boolean {
        val slots = cloudSlots
        if (slots.isEmpty()) {
            // Turned off: turning it on again starts from then
            file.delete()
            return true
        }
        val user = cloud.userKey ?: return true
        // Until the list was read completely once, galleries favorited long ago would look new
        if (cloud.refreshedAt == 0L) return true
        val inSlots = cloud.galleries.filter { it.slot in slots }
        val stored = load(file)?.takeIf { it.userKey == user }
        // A slot chosen just now: what it holds already is left alone
        val chosenNow = slots - stored?.slots.orEmpty()
        val state = State(
            userKey = user,
            slots = slots,
            handled = stored?.handled.orEmpty() + inSlots.filter { it.slot in chosenNow }.map { it.gid },
            unstarted = stored?.unstarted.orEmpty(),
            running = stored?.running.orEmpty(),
        )
        val new = inSlots.filter { it.gid !in state.handled }
        // Galleries that left the chosen slots are forgotten: put back in later, they count as new
        val kept = state.handled.intersect(inSlots.mapTo(HashSet()) { it.gid })
        if (new.isEmpty()) {
            val resumed = resume(state.copy(handled = kept))
            if (resumed != stored) save(file, resumed)
            return true
        }
        // Fork: reuse metadata already in local DB before hitting the network (spares API calls when already visited)
        val cached = EhDB.loadGalleries(new.map { it.gid }).associateBy { it.gid }
        val infos = new.map { entry ->
            val local = cached[entry.gid]
            if (local != null && local.pages > 0) {
                BaseGalleryInfo(
                    gid = local.gid,
                    token = entry.token.ifEmpty { local.token },
                    title = local.title?.takeIf { it.isNotEmpty() } ?: entry.title,
                    titleJpn = local.titleJpn?.takeIf { it.isNotEmpty() } ?: entry.titleJpn,
                    thumbKey = local.thumbKey,
                    category = if (local.category != 0) local.category else entry.category,
                    posted = local.posted,
                    uploader = local.uploader ?: entry.uploader,
                    rating = local.rating,
                    simpleTags = local.simpleTags,
                    pages = local.pages,
                    simpleLanguage = local.simpleLanguage,
                )
            } else {
                BaseGalleryInfo(
                    gid = entry.gid,
                    token = entry.token,
                    title = entry.title,
                    titleJpn = entry.titleJpn,
                    uploader = entry.uploader,
                    category = entry.category,
                )
            }
        }
        // Fork: batch API first, falling back to gallery detail HTML when api.php is blocked/banned on this node
        val fill = fillMetadata(infos)
        val slotOf = new.associate { it.gid to it.slot }
        val started = HashSet<Long>()
        val listed = HashSet<Long>()
        val resolved = infos.filter { it.gid !in fill.failedGids }
        resolved.forEach { info ->
            // A removed gallery the API and detail page have nothing for cannot be downloaded
            if (info.pages > 0 && !DownloadManager.containDownloadInfo(info.gid)) {
                if (add(info, slotOf[info.gid])) started += info.gid else listed += info.gid
            }
        }
        activeHere += started
        val added = state.copy(
            handled = kept + resolved.map { it.gid },
            unstarted = state.unstarted + listed,
            running = state.running + started.associateWith { 0 },
        )
        // The ones just added are not in the downloads yet when started through the service
        save(file, resume(added, skip = started + listed))
        if (started.isNotEmpty() || listed.isNotEmpty()) {
            logcat(TAG) { "Added ${started.size + listed.size} galleries of slots $slots to the downloads (fallback=${fill.usedDetailFallback})" }
        }
        if (fill.failedGids.isNotEmpty()) {
            fill.error?.let {
                logcat(TAG, it)
                reportIssue(AutoDownloadIssueStage.FETCH_GALLERY, it)
            }
            return false
        }
        clearIssue(AutoDownloadIssueStage.FETCH_GALLERY)
        return true
    }

    private suspend fun checkQueue() = mutex.withLock {
        try {
            val allResolved = checkQueueLocked()
            queueDue = !allResolved
        } catch (e: CancellationException) {
            queueDue = true
            throw e
        } catch (e: Throwable) {
            queueDue = true
            reportIssue(AutoDownloadIssueStage.FETCH_GALLERY, e)
            throw e
        }
    }

    /** [checkLocked] for 「待下载」: its galleries are local favorites, their details in the database. */
    private suspend fun checkQueueLocked(): Boolean {
        if (!queueOn) {
            // Turned off: turning it on again starts from then
            queueFile.delete()
            return true
        }
        val marks = ToDownload.marks().filterValues { it > 0 }
        val stored = load(queueFile)
        // Chosen just now: what it holds already is left alone
        val state = stored ?: State(userKey = "", slots = setOf(TO_DOWNLOAD_SLOT), handled = marks.keys, marks = marks)
        // Taken out and put back in since (another mark), a gallery is new again, even when not seen out
        val kept = state.marks.filter { (gid, mark) -> marks[gid] == mark }
        val new = marks.keys - kept.keys
        if (new.isEmpty()) {
            val resumed = resume(state.copy(handled = kept.keys, marks = kept))
            if (resumed != stored) save(queueFile, resumed)
            return true
        }
        val infos: List<BaseGalleryInfo> = EhDB.loadGalleries(new)
        // Pages unknown (a gallery the list told little of): asked via API with HTML detail fallback
        val fill = fillMetadata(infos)
        val started = HashSet<Long>()
        val listed = HashSet<Long>()
        val resolved = infos.filter { it.gid !in fill.failedGids }
        resolved.forEach { info ->
            if (info.pages > 0 && !DownloadManager.containDownloadInfo(info.gid)) {
                if (add(info, TO_DOWNLOAD_SLOT)) started += info.gid else listed += info.gid
            }
        }
        activeHere += started
        // One whose gallery is not in the database yet or failed metadata lookup is looked at again later
        val handled = kept + resolved.associate { it.gid to marks.getValue(it.gid) }
        val added = state.copy(
            handled = handled.keys,
            marks = handled,
            unstarted = state.unstarted + listed,
            running = state.running + started.associateWith { 0 },
        )
        save(queueFile, resume(added, skip = started + listed))
        if (started.isNotEmpty() || listed.isNotEmpty()) {
            logcat(TAG) { "Added ${started.size + listed.size} galleries of 待下载 to the downloads (fallback=${fill.usedDetailFallback})" }
        }
        if (fill.failedGids.isNotEmpty()) {
            fill.error?.let {
                logcat(TAG, it)
                reportIssue(AutoDownloadIssueStage.FETCH_GALLERY, it)
            }
            return false
        }
        clearIssue(AutoDownloadIssueStage.FETCH_GALLERY)
        return true
    }

    private suspend fun fillMetadata(infos: List<BaseGalleryInfo>): AutoDownloadRetry.MetadataFillResult = AutoDownloadRetry.fillMissingMetadata(
        infos = infos,
        fetchByApi = { list -> withContext(Dispatchers.IO) { EhEngine.fillGalleryListByApi(list) } },
        fetchDetail = { info ->
            val detail = withContext(Dispatchers.IO) {
                try {
                    EhEngine.getGalleryDetail(EhUrl.getGalleryDetailUrl(info.gid, info.token))
                } catch (e: GalleryUnavailableException) {
                    restoredDetail(info.gid, info.token, info) ?: throw e
                }
            }
            applyDetail(info, detail)
        },
        delayMs = { delay(it) },
        isExternal = { isWnacg(it) || isAnthologyChapter(it) },
    )

    private fun applyDetail(target: BaseGalleryInfo, detail: GalleryDetail) {
        val src = detail.galleryInfo
        target.apply {
            if (!src.title.isNullOrEmpty()) title = src.title
            if (!src.titleJpn.isNullOrEmpty()) titleJpn = src.titleJpn
            if (!src.thumbKey.isNullOrEmpty()) thumbKey = src.thumbKey
            if (src.category != 0) category = src.category
            if (!src.posted.isNullOrEmpty()) posted = src.posted
            if (!src.uploader.isNullOrEmpty()) uploader = src.uploader
            if (src.rating != 0f) rating = src.rating
            if (!src.simpleTags.isNullOrEmpty()) simpleTags = src.simpleTags
            if (src.pages > 0) pages = src.pages
            if (!src.simpleLanguage.isNullOrEmpty()) simpleLanguage = src.simpleLanguage
        }
    }

    /**
     * Starts the downloads of [state] not started or failed, see [AutoDownloadRetry]; those that finished or the user
     * stopped or removed are forgotten.
     */
    private fun resume(state: State, skip: Set<Long> = emptySet()): State {
        if (state.unstarted.isEmpty() && state.running.isEmpty()) return state
        (state.running.keys + state.unstarted).forEach { gid ->
            val now = DownloadManager.getDownloadState(gid)
            if (now == DownloadInfo.STATE_WAIT || now == DownloadInfo.STATE_DOWNLOAD) activeHere += gid
        }
        val plan = AutoDownloadRetry.plan(
            state.unstarted,
            state.running,
            DownloadManager::getDownloadState,
            online || isOnlineNow(),
            skip,
            activeHere::contains,
        )
        if (plan.gaveUp.isNotEmpty()) {
            reportIssue(AutoDownloadIssueStage.DOWNLOAD, appCtx.getString(R.string.onedrive_sync_auto_download_gave_up))
        }
        if (plan.start.isEmpty()) return state.copy(unstarted = plan.unstarted, running = plan.running)
        return try {
            with(appCtx) { DownloadService.startRangeDownload(plan.start.toLongArray()) }
            activeHere += plan.start
            clearIssue(AutoDownloadIssueStage.DOWNLOAD)
            logcat(TAG) { "Started ${plan.start.size} downloads again" }
            state.copy(unstarted = plan.unstarted, running = plan.running)
        } catch (e: IllegalStateException) {
            // Still in the background: when the app comes to the front; if already in foreground, surface why
            logcat(TAG, e)
            if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                reportIssue(AutoDownloadIssueStage.DOWNLOAD, e)
            }
            state.copy(unstarted = plan.unstartedIfRefused, running = plan.runningIfRefused)
        }
    }

    private fun NetworkCapabilities.isUsable(): Boolean = AutoDownloadRetry.isNetworkUsable(
        hasInternet = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        isCaptivePortal = hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
    )

    private fun isOnlineNow(): Boolean {
        val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork) ?: return false
        return capabilities.isUsable()
    }

    private fun formatError(e: Throwable): String = when (e) {
        is IpBannedException -> e.message?.takeIf { it.isNotBlank() } ?: appCtx.getString(R.string.error_ip_banned)
        is CloudflareBypassException -> appCtx.getString(R.string.onedrive_sync_auto_download_cloudflare)
        is NotLoggedInException -> appCtx.getString(R.string.onedrive_sync_auto_download_not_signed_in)
        is QuotaExceededException -> appCtx.getString(R.string.onedrive_sync_auto_download_quota_exceeded)
        is InsufficientGpException -> e.message?.takeIf { it.isNotBlank() } ?: appCtx.getString(R.string.insufficient_funds)
        is OneDriveException -> OneDriveSync.errorMessage(e)
        else -> e.displayString().takeUnless {
            it == appCtx.getString(R.string.error_unknown) && e.javaClass.simpleName.isNotBlank()
        } ?: e.javaClass.simpleName
    }

    /** True when the download started, false when it is only listed: Android did not let the app start it. */
    private suspend fun add(info: BaseGalleryInfo, slot: Int?): Boolean {
        // The label chosen for its slot, else the default one; a label deleted since falls back too
        val slotLabel = slot?.let { OneDriveSyncState.parseSlotLabels(OneDriveSyncState.autoDownloadLabels.value)[it.toString()] }
        val label = slotLabel?.takeIf { DownloadManager.containLabel(it) }
            ?: Settings.defaultDownloadLabel.takeIf { Settings.hasDefaultDownloadLabel && DownloadManager.containLabel(it) }
        try {
            with(appCtx) { DownloadService.startDownload(info, label) }
            return true
        } catch (e: IllegalStateException) {
            // Android does not let a background app start the download service: listed, started by resume later
            logcat(TAG, e)
            if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                reportIssue(AutoDownloadIssueStage.DOWNLOAD, e)
            }
            val download = DownloadInfo(info.asEntity(), info.downloadDirname())
            download.label = label
            download.state = DownloadInfo.STATE_NONE
            DownloadManager.addDownload(listOf(download))
            return false
        }
    }

    private fun load(file: File): State? = runCatching { json.decodeFromString(State.serializer(), file.readText()) }
        .onFailure { if (file.exists()) logcat(TAG, it) }
        .getOrNull()

    private fun save(file: File, state: State) {
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(json.encodeToString(State.serializer(), state))
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }
}
