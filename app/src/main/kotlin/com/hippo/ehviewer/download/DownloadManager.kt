/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer.download

import android.net.Uri
import android.util.SparseLongArray
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisallowComposableCalls
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.util.size
import arrow.fx.coroutines.parMapNotNull
import com.ehviewer.core.data.model.asEntity
import com.ehviewer.core.database.model.DownloadArtist
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.database.model.DownloadLabel
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.find
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.files.toUri
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.preferences.edit
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.mapNotNull
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.anthology.isAnthologyChapter
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.exception.FatalException
import com.hippo.ehviewer.client.exception.GalleryUnavailableException
import com.hippo.ehviewer.restore.PandaChaikaApi
import com.hippo.ehviewer.restore.PandaChaikaDownload
import com.hippo.ehviewer.restore.PandaChaikaPreviews
import com.hippo.ehviewer.restore.RestoredGalleries
import com.hippo.ehviewer.spider.COMIC_INFO_FILE
import com.hippo.ehviewer.spider.SpeedTracker
import com.hippo.ehviewer.spider.SpiderQueen
import com.hippo.ehviewer.spider.SpiderQueen.Companion.SPIDER_INFO_FILENAME
import com.hippo.ehviewer.spider.SpiderQueen.OnSpiderListener
import com.hippo.ehviewer.spider.downloadDirname
import com.hippo.ehviewer.spider.getComicInfo
import com.hippo.ehviewer.spider.readComicInfo
import com.hippo.ehviewer.spider.readCompatFromPath
import com.hippo.ehviewer.spider.toSimpleTags
import com.hippo.ehviewer.sync.AutoDownload
import com.hippo.ehviewer.util.AppConfig
import com.hippo.ehviewer.util.displayString
import com.hippo.ehviewer.util.insertWith
import com.hippo.ehviewer.util.runAssertingNotMainThread
import com.hippo.ehviewer.wnacg.WnacgDownload
import com.hippo.ehviewer.wnacg.isWnacg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import moe.tarsin.coroutines.runSuspendCatching
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import splitties.init.appCtx

object DownloadManager : OnSpiderListener, CoroutineScope {
    override val coroutineContext = Dispatchers.IO + Job()

    // All download info list
    private val allInfoList = runAssertingNotMainThread { EhDB.getAllDownloadInfo() as MutableList }

    val downloadInfoList: List<DownloadInfo>
        get() = allInfoList

    // All download info map
    private val mAllInfoMap = allInfoList.associateBy { it.gid } as MutableMap<Long, DownloadInfo>

    // All labels without default label
    // Create the SnapshotStateList first in case the database query is time-consuming
    val labelList = mutableStateListOf<DownloadLabel>().apply {
        addAll(runAssertingNotMainThread { EhDB.getAllDownloadLabelList() })
    }

    // Store download info wait to start
    private val mWaitList = ArrayDeque<DownloadInfo>()
    private var mDownloadListener: DownloadListener? = null
    private var mCurrentTask: DownloadInfo? = null
    private var mCurrentSpider: SpiderQueen? = null

    // Fork: the download of a gallery restored from PandaChika, in place of a spider, see startPandaChaikaDownload
    private var mCurrentPanda: Job? = null

    // Fork: last page failure reason of mCurrentTask, forwarded to AutoDownload when an auto-downloaded gallery fails
    @Volatile
    private var mCurrentTaskLastError: String? = null

    private val mutableNotifyFlow = MutableSharedFlow<DownloadInfo>(extraBufferCapacity = 1)
    val notifyFlow = mutableNotifyFlow.asSharedFlow()

    private val mutex = Mutex()

    private val sortMutex = Mutex()
    private val sortMode
        get() = SortMode.from(Settings.downloadSortMode.value)

    var isInitialized by mutableStateOf(false)
        private set

    init {
        launch {
            val mode = sortMode
            if (mode != SortMode.Default) sortDownloads(mode)
            isInitialized = true
        }
    }

    fun containLabel(label: String?): Boolean {
        if (label == null) {
            return false
        }
        return labelList.any { it.label == label }
    }

    fun containDownloadInfo(gid: Long) = mAllInfoMap.containsKey(gid)

    fun getDownloadInfo(gid: Long) = mAllInfoMap[gid]

    fun getDownloadState(gid: Long): Int {
        val info = mAllInfoMap[gid]
        return info?.state ?: DownloadInfo.STATE_INVALID
    }

    fun setDownloadListener(listener: DownloadListener?) {
        mDownloadListener = listener
    }

    private suspend fun ensureDownload() {
        mutex.withLock {
            if (mCurrentTask != null) {
                // Only one download
                return
            }

            // Get download from wait list
            if (!mWaitList.isEmpty()) {
                val info = mWaitList.removeFirst()
                mCurrentTask = info
                with(info) {
                    archiveFile?.let {
                        // Fork: of a download of some pages, those
                        val count = PartialDownloads.count(gid, pages) ?: pages
                        return onFinish(count, count, count, failed = false)
                    }
                    // Fork: a gallery E-Hentai removed downloads its archive from PandaChika
                    if (RestoredGalleries.isRestored(gid)) return startPandaChaikaDownload(this)
                    // Fork: an album of 紳士漫畫 downloads from its site, see wnacg/
                    if (isWnacg(gid)) return startWnacgDownload(this)
                }
                startSpider(info)
            }
        }
    }

    // Fork: out of ensureDownload, also for a gallery that turns out to be on E-Hentai, see startPandaChaikaDownload
    private suspend fun startSpider(info: DownloadInfo) {
        mCurrentTaskLastError = null
        with(info) {
            state = DownloadInfo.STATE_DOWNLOAD
            speed = -1
            remaining = -1
            total = -1
            finished = 0
            downloaded = 0
            legacy = -1
        }
        val spider = SpiderQueen.obtainSpiderQueen(info, SpiderQueen.MODE_DOWNLOAD)
        mCurrentSpider = spider
        spider.addOnSpiderListener(this)
        // Update in DB
        EhDB.putDownloadInfo(info)
        // Start speed count
        mSpeedReminder.start()
        // Notify start downloading
        mDownloadListener?.onStart(info)
        // Notify state update
        mutableNotifyFlow.emit(info)
    }

    /**
     * Fork: downloads [info], a gallery restored from PandaChika, as "<gid>.zip". Respects [PartialDownloads] by
     * fetching only the picked pages via HTTP Range when partial pages were selected, otherwise streams the full
     * archive. E-Hentai is asked first: one found by a search may still be there, hidden from the search by the
     * filters of the account.
     */
    private suspend fun startPandaChaikaDownload(info: DownloadInfo, checkEhFirst: Boolean = true) {
        mCurrentTaskLastError = null
        val initialTotal = PartialDownloads.count(info.gid, info.pages) ?: info.pages.coerceAtLeast(1)
        with(info) {
            state = DownloadInfo.STATE_DOWNLOAD
            speed = -1
            remaining = -1
            total = initialTotal
            finished = 0
            downloaded = 0
            legacy = -1
        }
        EhDB.putDownloadInfo(info)
        mSpeedReminder.start()
        mDownloadListener?.onStart(info)
        mutableNotifyFlow.emit(info)
        mCurrentPanda = launch {
            val onEh = if (checkEhFirst) {
                runSuspendCatching { EhEngine.getGalleryDetail(EhUrl.getGalleryDetailUrl(info.gid, info.token)) }
                    .onFailure { if (it !is GalleryUnavailableException) logcat(TAG, it) }
                    .getOrNull()
                    ?.previewList?.isNotEmpty() == true
            } else {
                false
            }
            if (onEh) {
                RestoredGalleries.dismiss(info.gid)
                mutex.withLock {
                    if (mCurrentTask === info) {
                        mCurrentPanda = null
                        startSpider(info)
                    }
                }
                return@launch
            }
            var total = initialTotal
            var partial = PartialDownloads.count(info.gid, info.pages) != null
            val failed = try {
                val result = PandaChaikaDownload.download(
                    info = info,
                    onPages = { galleryPages, downloadPages, isPartial ->
                        total = downloadPages.coerceAtLeast(1)
                        partial = isPartial
                        if (mCurrentTask === info) {
                            info.total = total
                            if (info.pages <= 0 && galleryPages > 0) {
                                info.pages = galleryPages
                                EhDB.putDownloadInfo(info)
                            }
                            mutableNotifyFlow.emit(info)
                        }
                    },
                    onPage = { index, done ->
                        if (index >= 0) mSpeedReminder.onDone(index)
                        if (mCurrentTask === info) {
                            info.finished = done
                            info.downloaded = done
                            mDownloadListener?.onDownload(info)
                            mutableNotifyFlow.emit(info)
                        }
                    },
                    onPageProgress = { index, size, done, read ->
                        if (size != Long.MAX_VALUE && size > 0) {
                            mSpeedReminder.onDownload(index, size, done, read)
                        }
                    },
                    onArchiveProgress = { size, done, read ->
                        if (size != Long.MAX_VALUE && size > 0) {
                            // As if the pages were of the same size: the one received in part is the one downloading
                            val pages = total.coerceAtLeast(1)
                            val perPage = (size / pages).coerceAtLeast(1)
                            val donePages = (done / perPage).toInt().coerceAtMost(pages)
                            mSpeedReminder.onDownload(0, perPage, done - donePages * perPage, read)
                            if (donePages != info.finished && mCurrentTask === info) {
                                info.finished = donePages
                                info.downloaded = donePages
                                mDownloadListener?.onDownload(info)
                                mutableNotifyFlow.emit(info)
                            }
                        }
                    },
                )
                total = result.downloadedPages.coerceAtLeast(1)
                partial = result.partial
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(TAG, e)
                mCurrentTaskLastError = e.displayString()
                true
            }
            if (mCurrentTask === info) {
                mCurrentPanda = null
                if (!failed) {
                    PandaChaikaPreviews.invalidate(info.gid)
                    ArchivePages.refresh(info)
                }
                onFinish(
                    if (failed) (if (partial) info.finished else 0) else total,
                    if (failed) (if (partial) info.downloaded else 0) else total,
                    total,
                    failed,
                )
            }
        }
    }

    /**
     * Fork: downloads [info], an album of 紳士漫畫, as "<gid>.zip", see WnacgDownload. In place of a spider, as
     * startPandaChaikaDownload.
     */
    private suspend fun startWnacgDownload(info: DownloadInfo) {
        mCurrentTaskLastError = null
        with(info) {
            state = DownloadInfo.STATE_DOWNLOAD
            speed = -1
            remaining = -1
            total = pages.coerceAtLeast(1)
            finished = 0
            downloaded = 0
            legacy = -1
        }
        EhDB.putDownloadInfo(info)
        mSpeedReminder.start()
        mDownloadListener?.onStart(info)
        mutableNotifyFlow.emit(info)
        mCurrentPanda = launch {
            var total = info.total
            val failed = try {
                WnacgDownload.download(
                    info,
                    onPages = { pages ->
                        total = pages
                        if (mCurrentTask === info) {
                            info.total = pages
                            if (info.pages != pages) {
                                info.pages = pages
                                EhDB.putDownloadInfo(info)
                            }
                            mutableNotifyFlow.emit(info)
                        }
                    },
                    onPage = { index, done ->
                        mSpeedReminder.onDone(index)
                        if (mCurrentTask === info) {
                            info.finished = done
                            info.downloaded = done
                            mDownloadListener?.onDownload(info)
                            mutableNotifyFlow.emit(info)
                        }
                    },
                    onProgress = { index, size, done, read ->
                        if (size != Long.MAX_VALUE && size > 0) mSpeedReminder.onDownload(index, size, done, read)
                    },
                )
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(TAG, e)
                true
            }
            if (mCurrentTask === info) {
                mCurrentPanda = null
                onFinish(if (failed) info.finished else total, if (failed) info.downloaded else total, total, failed)
            }
        }
    }

    suspend fun startDownload(galleryInfo: BaseGalleryInfo, label: String?) {
        // Fork: one found on PandaChika by a search downloads from there, see RestoredGalleries.promote
        RestoredGalleries.promote(galleryInfo.gid)
        if (mCurrentTask?.gid == galleryInfo.gid) {
            // It is current task
            return
        }

        // Check in download list
        var info = mAllInfoMap[galleryInfo.gid]
        if (info != null) { // Get it in download list
            if (info.state != DownloadInfo.STATE_WAIT) {
                // Set state DownloadInfo.STATE_WAIT
                info.state = DownloadInfo.STATE_WAIT
                // Add to wait list
                mWaitList.add(info)
                // Update in DB
                EhDB.putDownloadInfo(info)
                // Notify state update
                mutableNotifyFlow.emit(info)
                // Make sure download is running
                ensureDownload()
            }
        } else {
            // It is new download info
            info = DownloadInfo(galleryInfo.asEntity(), galleryInfo.downloadDirname())
            info.label = label
            info.state = DownloadInfo.STATE_WAIT
            val initialArtists = galleryInfo.getComicInfo().penciller.orEmpty()
            if (initialArtists.isNotEmpty()) {
                info.artistInfoList = DownloadArtist.from(info.gid, initialArtists)
            }
            // Add to all download list and map
            sortMutex.withLock {
                allInfoList.insertWith(info, sortMode.comparator())
            }
            mAllInfoMap[galleryInfo.gid] = info

            // Add to wait list
            mWaitList.add(info)

            // Save to
            EhDB.putDownloadInfo(info)
            if (info.artistInfoList.isNotEmpty()) {
                EhDB.putDownloadArtist(info.gid, info.artistInfoList)
            }

            // Notify
            mutableNotifyFlow.emit(info)
            // Make sure download is running
            ensureDownload()

            // Add it to history
            EhDB.putHistoryInfo(info)
        }
    }

    suspend fun startRangeDownload(gidList: LongArray) {
        val updateList = gidList.mapNotNull { mAllInfoMap[it] }
            .filter {
                when (it.state) {
                    DownloadInfo.STATE_NONE, DownloadInfo.STATE_FAILED, DownloadInfo.STATE_FINISH -> true
                    else -> false
                }
            }
        if (updateList.isNotEmpty()) {
            updateList.onEach {
                RestoredGalleries.promote(it.gid)
                it.state = DownloadInfo.STATE_WAIT
                EhDB.putDownloadInfo(it)
                mutableNotifyFlow.emit(it)
            }
            mWaitList.addAll(updateList)
            ensureDownload()
        }
    }

    @Stable
    @Composable
    fun collectDownloadState(gid: Long): State<Int> = remember {
        notifyFlow.transform { if (it.gid == gid) emit(getDownloadState(gid)) }
    }.collectAsState(getDownloadState(gid))

    @Stable
    @Composable
    fun collectContainDownloadInfo(gid: Long): State<Boolean> = remember {
        notifyFlow.transform { if (it.gid == gid) emit(containDownloadInfo(gid)) }
    }.collectAsState(containDownloadInfo(gid))

    @Stable
    @Composable
    inline fun <T> updatedDownloadInfo(info: DownloadInfo, crossinline transform: @DisallowComposableCalls DownloadInfo.() -> T): T = remember {
        notifyFlow.transform { if (it.gid == info.gid) emit(transform(it)) }
    }.collectAsState(transform(info)).value

    suspend fun startAllDownload() {
        val updateList = sortMutex.withLock {
            allInfoList.filter {
                when (it.state) {
                    DownloadInfo.STATE_NONE, DownloadInfo.STATE_FAILED -> true
                    else -> false
                }
            }
        }
        if (updateList.isNotEmpty()) {
            updateList.onEach {
                RestoredGalleries.promote(it.gid)
                it.state = DownloadInfo.STATE_WAIT
                EhDB.putDownloadInfo(it)
                mutableNotifyFlow.emit(it)
            }
            mWaitList.addAll(updateList)
            ensureDownload()
        }
    }

    suspend fun addDownload(downloadInfoList: List<DownloadInfo>) = sortMutex.withLock {
        val comparator = sortMode.comparator()
        downloadInfoList.forEach { info ->
            RestoredGalleries.promote(info.gid)
            if (containDownloadInfo(info.gid)) return@forEach

            // Ensure download state
            if (DownloadInfo.STATE_WAIT == info.state || DownloadInfo.STATE_DOWNLOAD == info.state) {
                info.state = DownloadInfo.STATE_NONE
            }

            // Add to all download list and map
            allInfoList.insertWith(info, comparator)
            mAllInfoMap[info.gid] = info

            // Save to
            EhDB.putDownloadInfo(info)
            EhDB.putDownloadArtist(info.gid, info.artistInfoList)
        }
    }

    suspend fun addDownloadLabel(downloadLabelList: List<DownloadLabel>) {
        val offset = downloadLabelList.size
        downloadLabelList.forEachIndexed { index, label ->
            if (!containLabel(label.label)) {
                label.position = index + offset
                labelList.add(EhDB.addDownloadLabel(label))
            }
        }
    }

    suspend fun restoreDownload(galleryInfo: BaseGalleryInfo, dirname: String) {
        val info = DownloadInfo(galleryInfo.asEntity(), dirname)
        info.state = DownloadInfo.STATE_NONE

        // Add to all download list and map
        sortMutex.withLock {
            allInfoList.insertWith(info, sortMode.comparator())
        }
        mAllInfoMap[galleryInfo.gid] = info

        // Save to
        EhDB.putDownloadInfo(info)

        // Notify
        mutableNotifyFlow.emit(info)
    }

    suspend fun stopDownload(gid: Long) {
        val info = stopDownloadInternal(gid)
        if (info != null) {
            // Update listener
            mutableNotifyFlow.emit(info)
            // Ensure download
            ensureDownload()
        }
    }

    suspend fun stopRangeDownload(gidList: LongArray) {
        stopRangeDownloadInternal(gidList)

        // Update listener
        gidList.mapNotNull { mAllInfoMap[it] }.forEach {
            mutableNotifyFlow.emit(it)
        }

        // Ensure download
        ensureDownload()
    }

    suspend fun stopAllDownload() {
        stopAllDownloadReturningGids()
    }

    private suspend fun stopAllDownloadReturningGids(): List<Long> = mutex.withLock {
        val stopped = ArrayList<Long>(mWaitList.size + 1)
        // Stop all in wait list
        for (info in mWaitList) {
            stopped += info.gid
            info.state = DownloadInfo.STATE_NONE
            // Update in DB
            EhDB.putDownloadInfo(info)

            // Notify
            mutableNotifyFlow.emit(info)
        }
        mWaitList.clear()

        // Stop current
        val info = stopCurrentDownloadInternal()
        info?.let {
            stopped += it.gid
            mutableNotifyFlow.emit(it)
        }
        stopped
    }

    suspend fun deleteDownload(gid: Long, deleteFiles: Boolean = false) {
        stopDownloadInternal(gid)
        val info = mAllInfoMap[gid]
        if (info != null) {
            // Fork: and the pages picked, see PartialDownloads
            PartialDownloads.remove(gid)
            // Remove from DB
            EhDB.removeDownloadInfo(info)

            // Remove all list and map
            sortMutex.withLock {
                allInfoList.remove(info)
            }
            mAllInfoMap.remove(info.gid)

            // Update listener
            mutableNotifyFlow.emit(info)

            // Ensure download
            ensureDownload()

            if (deleteFiles) {
                info.downloadDir?.delete()
                info.tempDownloadDir?.delete()
                EhDB.removeDownloadDirname(info.gid)
            }
        }
    }

    suspend fun deleteRangeDownload(gidList: LongArray) {
        stopRangeDownloadInternal(gidList)
        val list = gidList.mapNotNull { gid ->
            mAllInfoMap.remove(gid)
        }
        // Fork: and the pages picked, see PartialDownloads
        PartialDownloads.remove(list.map { it.gid })
        EhDB.removeDownloadInfo(list)
        sortMutex.withLock {
            allInfoList.removeAll(list.toSet())
        }

        // Update listener
        list.forEach { mutableNotifyFlow.emit(it) }

        // Ensure download
        ensureDownload()
    }

    suspend fun sortDownloads(mode: SortMode) = sortMutex.withLock {
        allInfoList.sortWith(mode.comparator())
    }

    suspend fun resetAllReadingProgress() = runCatching {
        EhDB.clearProgressInfo()
    }.onFailure { logcat(it) }

    // Update in DB
    // Update listener
    // No ensureDownload
    private suspend fun stopDownloadInternal(gid: Long): DownloadInfo? {
        // Check current task
        if (mCurrentTask?.gid == gid) {
            // Stop current
            return stopCurrentDownloadInternal()
        }
        val iterator = mWaitList.iterator()
        while (iterator.hasNext()) {
            val info = iterator.next()
            if (info.gid == gid) {
                // Remove from wait list
                iterator.remove()
                // Update state
                info.state = DownloadInfo.STATE_NONE
                // Update in DB
                EhDB.putDownloadInfo(info)
                return info
            }
        }
        return null
    }

    // Update in DB
    // Update mDownloadListener
    private suspend fun stopCurrentDownloadInternal(): DownloadInfo? {
        val info = mCurrentTask
        val spider = mCurrentSpider
        // Release spider
        if (spider != null) {
            spider.removeOnSpiderListener(this@DownloadManager)
            SpiderQueen.releaseSpiderQueen(spider, SpiderQueen.MODE_DOWNLOAD)
        }
        mCurrentTask = null
        mCurrentSpider = null
        mCurrentTaskLastError = null
        // Fork: and the download from PandaChika
        mCurrentPanda?.cancel()
        mCurrentPanda = null
        // Stop speed reminder
        mSpeedReminder.stop()
        if (info == null) {
            return null
        }

        // Update state
        info.state = DownloadInfo.STATE_NONE
        // Update in DB
        EhDB.putDownloadInfo(info)
        // Listener
        mDownloadListener?.onCancel(info)
        return info
    }

    // Update in DB
    // Update mDownloadListener
    private suspend fun stopRangeDownloadInternal(gidList: LongArray) {
        // Two way
        if (gidList.size < mWaitList.size) {
            for (element in gidList) {
                stopDownloadInternal(element)
            }
        } else {
            // Check current task
            if (mCurrentTask != null && gidList.contains(mCurrentTask!!.gid)) {
                // Stop current
                stopCurrentDownloadInternal()
            }

            // Check all in wait list
            val iterator = mWaitList.iterator()
            while (iterator.hasNext()) {
                val info = iterator.next()
                if (gidList.contains(info.gid)) {
                    // Remove from wait list
                    iterator.remove()
                    // Update state
                    info.state = DownloadInfo.STATE_NONE
                    // Update in DB
                    EhDB.putDownloadInfo(info)
                }
            }
        }
    }

    /**
     * @param label Not allow new label
     */
    suspend fun changeLabel(list: Collection<DownloadInfo>, label: String?) {
        if (null != label && !containLabel(label)) {
            logcat(TAG, LogPriority.ERROR) { "Not exits label: $label" }
            return
        }
        list.forEach {
            it.label = label
        }
        EhDB.updateDownloadInfo(list)
    }

    suspend fun addLabel(label: String?) {
        if (label == null || containLabel(label)) {
            return
        }
        labelList.add(EhDB.addDownloadLabel(DownloadLabel(label, labelList.size)))
    }

    suspend fun renameLabel(from: String, to: String) {
        val index = labelList.indexOfFirst { it.label == from }
        if (index != -1) {
            val exist = labelList.removeAt(index)
            val new = exist.copy(label = to)
            labelList.add(index, new)
            EhDB.updateDownloadLabel(new)
            // Fork: the auto download labels follow
            AutoDownload.onLabelChanged(from, to)
            sortMutex.withLock {
                allInfoList.forEach {
                    if (it.label == from) {
                        it.label = to
                    }
                }
            }
        }
    }

    suspend fun deleteLabel(label: String) {
        with(labelList) {
            val index = indexOfFirst { it.label == label }
            val item = get(index)
            EhDB.removeDownloadLabel(item)
            subList(index + 1, size).forEach {
                it.position--
            }
            removeAt(index)
        }
        // Fork: the auto download labels follow
        AutoDownload.onLabelChanged(label, null)
        sortMutex.withLock {
            allInfoList.forEach {
                if (it.label == label) {
                    it.label = null
                }
            }
        }
    }

    suspend fun readMetadataFromLocal() {
        val list = sortMutex.withLock {
            allInfoList.mapNotNull {
                val updateGallery = it.pages == 0 || it.simpleTags == null
                val updateArtist = it.artistInfoList.isEmpty()
                if (updateGallery || updateArtist) {
                    Triple(it, updateGallery, updateArtist)
                } else {
                    null
                }
            }
        }.parMapNotNull(concurrency = 5) { (info, updateGallery, updateArtist) ->
            info.downloadDir?.run {
                val comicInfo = find(COMIC_INFO_FILE)?.let { readComicInfo(it) }
                if (comicInfo != null) {
                    val galleryInfo = if (updateGallery) {
                        info.pages = comicInfo.pageCount
                        info.simpleTags = comicInfo.toSimpleTags()
                        info.galleryInfo
                    } else {
                        null
                    }

                    val artistList = if (updateArtist && comicInfo.penciller != null) {
                        info.artistInfoList = DownloadArtist.from(info.gid, comicInfo.penciller)
                        info.gid to info.artistInfoList
                    } else {
                        null
                    }

                    if (galleryInfo != null || artistList != null) {
                        galleryInfo to artistList
                    } else {
                        null
                    }
                } else if (info.pages == 0) {
                    val galleryInfo = find(SPIDER_INFO_FILENAME)?.let {
                        readCompatFromPath(it)?.run {
                            info.pages = pages
                            info.galleryInfo
                        }
                    }

                    galleryInfo?.let { it to null }
                } else {
                    null
                }
            }
        }

        val galleryInfoList = buildList {
            list.forEach { (info, artists) ->
                info?.let {
                    add(it)
                }
                artists?.let { (gid, updateList) ->
                    EhDB.putDownloadArtist(gid, updateList)
                }
            }
        }
        if (galleryInfoList.isNotEmpty()) EhDB.updateGalleryInfo(galleryInfoList)
    }

    val isIdle: Boolean
        get() = mCurrentTask == null && mWaitList.isEmpty()

    override fun onGetPages(pages: Int) {
        launch {
            mCurrentTask?.let { info ->
                // Fork: of a download of some pages, those
                info.total = PartialDownloads.count(info.gid, pages) ?: pages
                mutableNotifyFlow.emit(info)
            } ?: logcat(TAG, LogPriority.ERROR) { "Current task is null, but it should not be" }
        }
    }

    override fun onFatal(error: FatalException) {
        launch {
            mDownloadListener?.onFatal(error)
            val stoppedGids = stopAllDownloadReturningGids()
            AutoDownload.onDownloadFatal(stoppedGids, error)
        }
    }

    override fun onGalleryUnavailable(error: GalleryUnavailableException) {
        launch {
            val info = mutex.withLock {
                val current = mCurrentTask ?: return@withLock null
                val spider = mCurrentSpider ?: return@withLock null
                spider.removeOnSpiderListener(this@DownloadManager)
                SpiderQueen.releaseSpiderQueen(spider, SpiderQueen.MODE_DOWNLOAD)
                mCurrentSpider = null
                current
            } ?: return@launch
            // Fork: E-Hentai removed this gallery (e.g. synced via OneDrive / 待下载 without local restored state);
            // fall back to PandaChika's archive instead of letting SpiderQueen fail every page with "Get pToken error".
            mCurrentPanda = launch {
                if (!isWnacg(info.gid) && !isAnthologyChapter(info.gid)) {
                    val gallery = runSuspendCatching { PandaChaikaApi.gallery(info.gid) }
                        .onFailure { logcat(TAG, it) }
                        .getOrNull()
                    if (gallery?.archiveUrl != null) {
                        RestoredGalleries.restore(info.gid, gallery)
                        mutex.withLock {
                            if (mCurrentTask === info) {
                                mCurrentPanda = null
                                startPandaChaikaDownload(info, checkEhFirst = false)
                            }
                        }
                        return@launch
                    }
                }
                if (mCurrentTask === info) {
                    mCurrentPanda = null
                    mCurrentTaskLastError = error.message?.takeIf { it.isNotBlank() }
                        ?: appCtx.getString(R.string.pandachaika_no_backup)
                    val total = PartialDownloads.count(info.gid, info.pages) ?: info.pages.coerceAtLeast(1)
                    onFinish(0, 0, total, failed = true)
                }
            }
        }
    }

    override fun onPageDownload(
        index: Int,
        contentLength: Long,
        receivedSize: Long,
        bytesRead: Int,
    ) {
        launch {
            mSpeedReminder.onDownload(index, contentLength, receivedSize, bytesRead)
        }
    }

    override fun onPageSuccess(index: Int, finished: Int, downloaded: Int, total: Int) {
        launch {
            mSpeedReminder.onDone(index)
            mCurrentTask?.let { info ->
                info.finished = finished
                info.downloaded = downloaded
                info.total = total
                mDownloadListener?.onDownload(info)
                mutableNotifyFlow.emit(info)
            } ?: logcat(TAG, LogPriority.ERROR) { "Current task is null, but it should not be" }
        }
    }

    override fun onPageFailure(
        index: Int,
        error: String?,
        finished: Int,
        downloaded: Int,
        total: Int,
    ) {
        if (!error.isNullOrBlank()) mCurrentTaskLastError = error
        launch {
            mSpeedReminder.onDone(index)
            mCurrentTask?.let { info ->
                info.finished = finished
                info.downloaded = downloaded
                info.total = total
                mutableNotifyFlow.emit(info)
            } ?: logcat(TAG, LogPriority.ERROR) { "Current task is null, but it should not be" }
        }
    }

    override fun onArchiveFailure(error: String) {
        mCurrentTaskLastError = appCtx.getString(R.string.download_archive_failed, error)
    }

    override fun onFinish(finished: Int, downloaded: Int, total: Int, failed: Boolean) {
        launch {
            mSpeedReminder.onFinish()
            mCurrentSpider?.let { spider ->
                mCurrentSpider = null
                spider.removeOnSpiderListener(DownloadManager)
                SpiderQueen.releaseSpiderQueen(spider, SpiderQueen.MODE_DOWNLOAD)
            }
            mCurrentTask?.let { info ->
                val lastError = mCurrentTaskLastError
                mCurrentTask = null
                mCurrentTaskLastError = null
                mSpeedReminder.stop()
                info.finished = finished
                info.downloaded = downloaded
                info.total = total
                info.legacy = total - finished
                info.state = if (failed) DownloadInfo.STATE_FAILED else DownloadInfo.STATE_FINISH
                EhDB.putDownloadInfo(info)
                mDownloadListener?.onFinish(info)
                mutableNotifyFlow.emit(info)
                if (failed) {
                    AutoDownload.onDownloadFailed(info.gid, EhUtils.getSuitableTitle(info), lastError)
                } else {
                    AutoDownload.onDownloadSucceeded(info.gid)
                }
                ensureDownload()
            } ?: logcat(TAG, LogPriority.ERROR) { "Current task is null, but it should not be" }
        }
    }

    interface DownloadListener {
        /**
         * Fatal error
         */
        fun onFatal(error: FatalException)

        /**
         * Start download
         */
        fun onStart(info: DownloadInfo)

        /**
         * Update download speed
         */
        fun onDownload(info: DownloadInfo)

        /**
         * Download done
         */
        fun onFinish(info: DownloadInfo)

        /**
         * Download done
         */
        fun onCancel(info: DownloadInfo)
    }

    private val mSpeedReminder = object {
        private val contentLengthMap = SparseLongArray()
        private val receivedSizeMap = SparseLongArray()
        private val tracker = SpeedTracker()
        private val mutex = Mutex()
        private var currentJob: Job? = null
        fun start() {
            if (currentJob == null) {
                currentJob = launch {
                    tracker.speedFlow().collect(::updateSpeed)
                }
            }
        }

        suspend fun stop() {
            tracker.reset()
            mutex.withLock {
                contentLengthMap.clear()
                receivedSizeMap.clear()
            }
            currentJob?.cancel()
            currentJob = null
        }

        suspend fun onDownload(index: Int, contentLength: Long, receivedSize: Long, bytesRead: Int) {
            mutex.withLock {
                contentLengthMap.put(index, contentLength)
                receivedSizeMap.put(index, receivedSize)
            }
            tracker.track(bytesRead)
        }

        suspend fun onDone(index: Int) {
            mutex.withLock {
                contentLengthMap.delete(index)
                receivedSizeMap.delete(index)
            }
        }

        suspend fun onFinish() {
            mutex.withLock {
                contentLengthMap.clear()
                receivedSizeMap.clear()
            }
        }

        private suspend fun updateSpeed(speed: Long) {
            mCurrentTask?.let { info ->
                info.speed = speed

                // Calculate remaining
                if (info.total <= 0) {
                    info.remaining = -1
                } else if (speed == 0L) {
                    info.remaining = 300L * 24L * 60L * 60L * 1000L // 300 days
                } else {
                    var downloadingCount = 0
                    var downloadingContentLengthSum = 0L
                    var totalSize = 0L
                    mutex.withLock {
                        for (i in 0..<contentLengthMap.size) {
                            val contentLength = contentLengthMap.valueAt(i)
                            val receivedSize = receivedSizeMap.valueAt(i)
                            downloadingCount++
                            downloadingContentLengthSum += contentLength
                            totalSize += contentLength - receivedSize
                        }
                    }
                    if (downloadingCount != 0) {
                        totalSize += downloadingContentLengthSum * (info.total - info.downloaded - downloadingCount) / downloadingCount
                        info.remaining = totalSize / speed * 1000
                    }
                }
                mDownloadListener?.onDownload(info)
                mutableNotifyFlow.emit(info)
            }
        }
    }

    private const val TAG = "DownloadManager"
}

var downloadLocation: Path
    get() = with(Settings) {
        if (downloadScheme != null) {
            Uri.Builder().apply {
                scheme(downloadScheme)
                encodedAuthority(downloadAuthority)
                encodedPath(downloadPath)
                encodedQuery(downloadQuery)
                encodedFragment(downloadFragment)
            }.build().toOkioPath()
        } else {
            AppConfig.defaultDownloadDir?.toOkioPath() ?: "".toPath()
        }
    }
    set(value) = with(value.toUri()) {
        Settings.edit {
            downloadScheme = scheme
            downloadAuthority = encodedAuthority
            downloadPath = encodedPath
            downloadQuery = encodedQuery
            downloadFragment = encodedFragment
        }
    }

val DownloadInfo.downloadDir get() = dirname?.let { downloadLocation / it }
val DownloadInfo.archiveFile get() = downloadDir?.run { find("$gid.cbz") ?: find("$gid.zip") }
val GalleryInfo.tempDownloadDir get() = AppConfig.externalTempPersistDir?.let { it / "$gid" }
