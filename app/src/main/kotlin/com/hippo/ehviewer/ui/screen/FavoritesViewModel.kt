package com.hippo.ehviewer.ui.screen

import androidx.collection.MutableLongSet
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.serialization.saved
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.map
import androidx.savedstate.compose.serialization.serializers.MutableStateSerializer
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.data.FavListUrlBuilder
import com.hippo.ehviewer.sync.FavoritesIndexSync
import com.hippo.ehviewer.sync.PendingProgress
import com.hippo.ehviewer.todownload.ToDownload
import com.hippo.ehviewer.ui.main.CHINESE_LANGUAGE_FILTER
import com.hippo.ehviewer.ui.main.EXCLUDE_CHINESE_LANGUAGE_FILTER
import com.hippo.ehviewer.ui.main.isChinese
import com.hippo.ehviewer.ui.tools.foldToLoadResult
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.tarsin.coroutines.runSuspendCatching

class FavoritesViewModel(savedStateHandle: SavedStateHandle) : ViewModel() {
    private val mutex = Mutex()

    val urlBuilder by savedStateHandle.saved(MutableStateSerializer()) {
        mutableStateOf(FavListUrlBuilder(favCat = Settings.recentFavCat))
    }

    val localFavCount = EhDB.localFavCount

    // Fork: the Chinese/non-Chinese filter applied last; the screen reloads when "汉" differs, also when it
    // changed on the gallery list while the favorites were in the back stack
    @Volatile
    var languageFilterApplied: Int? = null
        private set

    private fun currentLanguageMode(): Int = when (Settings.languageFilter.value) {
        CHINESE_LANGUAGE_FILTER -> CHINESE_LANGUAGE_FILTER
        EXCLUDE_CHINESE_LANGUAGE_FILTER -> EXCLUDE_CHINESE_LANGUAGE_FILTER
        else -> -1
    }

    private fun BaseGalleryInfo.matchesLanguageMode(mode: Int): Boolean = when (mode) {
        CHINESE_LANGUAGE_FILTER -> isChinese()
        EXCLUDE_CHINESE_LANGUAGE_FILTER -> !isChinese()
        else -> true
    }

    // Fork: and the size of 「待下载」, see ToDownload
    val toDownloadCount = ToDownload.gids.map { it.size }

    val data = snapshotFlow { urlBuilder.value.run { if (isToDownload) LIST_TO_DOWNLOAD else if (isLocal) LIST_LOCAL else LIST_CLOUD } }.flatMapLatest { list ->
        if (list == LIST_TO_DOWNLOAD) {
            // Fork: 「待下载」, a few galleries: all at once, the last put in first
            Pager(PagingConfig(20)) {
                object : PagingSource<Int, BaseGalleryInfo>() {
                    override fun getRefreshKey(state: PagingState<Int, BaseGalleryInfo>): Int? = null
                    override suspend fun load(params: LoadParams<Int>) = withIOContext {
                        val marks = ToDownload.marks()
                        val keyword = urlBuilder.value.keyword.orEmpty().trim()
                        val galleries = EhDB.loadGalleries(ToDownload.gids.value)
                            .filter { info -> keyword.isEmpty() || listOfNotNull(info.title, info.titleJpn).any { it.contains(keyword, ignoreCase = true) } }
                            .sortedByDescending { marks[it.gid] ?: 0 }
                        LoadResult.Page<Int, BaseGalleryInfo>(galleries, null, null)
                    }
                }
            }.flow.map { data ->
                val mode = currentLanguageMode()
                languageFilterApplied = mode
                data.filter { it.matchesLanguageMode(mode) }
            }
        } else if (list == LIST_LOCAL) {
            Pager(PagingConfig(20, jumpThreshold = 40)) {
                val keywordNow = urlBuilder.value.keyword.orEmpty()
                if (keywordNow.isBlank()) {
                    EhDB.localFavLazyList
                } else {
                    EhDB.searchLocalFav(keywordNow)
                }
            }.flow.map { data ->
                // Fork: "汉" / crossed "汉" on the search bar filters Chinese / non-Chinese galleries
                val mode = currentLanguageMode()
                languageFilterApplied = mode
                data.map<_, BaseGalleryInfo> { it }.filter { it.matchesLanguageMode(mode) }
            }
        } else {
            Pager(PagingConfig(DEFAULT_PAGE_SIZE, prefetchDistance = 20)) {
                object : PagingSource<String, BaseGalleryInfo>() {
                    override fun getRefreshKey(state: PagingState<String, BaseGalleryInfo>): String? = null
                    override suspend fun load(params: LoadParams<String>) = withIOContext {
                        val (url, favCat, user) = mutex.withLock {
                            with(urlBuilder.value) {
                                when (params) {
                                    is LoadParams.Prepend -> setIndex(params.key, isNext = false)
                                    is LoadParams.Append -> setIndex(params.key, isNext = true)
                                    is LoadParams.Refresh -> params.key?.let { setIndex(it, false) }
                                }
                                Triple(build(), favCat, FavoritesIndexSync.accountKey())
                            }
                        }
                        runSuspendCatching {
                            EhEngine.getFavorites(url)
                        }.foldToLoadResult { result ->
                            Settings.favCat = result.catArray.toTypedArray()
                            Settings.favCount = result.countArray.toIntArray()
                            Settings.favCloudCount = result.countArray.sum()
                            // The slot and account of this request: the user may have switched either meanwhile
                            FavoritesIndexSync.onPageLoaded(favCat, result, user)
                            // Fork: reading progress synced from another device for galleries never opened here
                            runSuspendCatching { PendingProgress.onListed(result.galleryInfoList) }
                            LoadResult.Page(result.galleryInfoList, result.prev, result.next)
                        }
                    }
                }
            }.flow.map { data ->
                // https://github.com/FooIbar/EhViewer/issues/1190
                // Workaround for duplicate items when sorting by favorited time
                val gidSet = MutableLongSet(DEFAULT_PAGE_SIZE)
                // Fork: "汉" / crossed "汉" on the search bar filters Chinese / non-Chinese galleries
                val mode = currentLanguageMode()
                languageFilterApplied = mode
                data.filter { gidSet.add(it.gid) && it.matchesLanguageMode(mode) }
            }
        }
    }.cachedIn(viewModelScope)
}

private const val DEFAULT_PAGE_SIZE = 50

private const val LIST_CLOUD = 0
private const val LIST_LOCAL = 1
private const val LIST_TO_DOWNLOAD = 2
