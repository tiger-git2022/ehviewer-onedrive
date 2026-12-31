package com.hippo.ehviewer.ui.screen

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.serialization.saved
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.cachedIn
import androidx.savedstate.compose.serialization.serializers.MutableStateSerializer
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_TOPLIST
import com.hippo.ehviewer.client.exception.NoHitsFoundException
import com.hippo.ehviewer.client.parser.GalleryListResult
import com.hippo.ehviewer.restore.BackupMerger
import com.hippo.ehviewer.restore.PandaChaikaMerger
import com.hippo.ehviewer.restore.RestoredGalleries
import com.hippo.ehviewer.restore.SearchProgress
import com.hippo.ehviewer.restore.SearchSite
import com.hippo.ehviewer.restore.SiteStatus
import com.hippo.ehviewer.restore.reportSearchStatus
import com.hippo.ehviewer.restore.searchingOn
import com.hippo.ehviewer.ui.tools.foldToLoadResult
import com.hippo.ehviewer.wnacg.wnacgMerger
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.tarsin.coroutines.runSuspendCatching

class GalleryListViewModel(lub: ListUrlBuilder, fromGallery: Boolean, savedStateHandle: SavedStateHandle) : ViewModel() {
    private val mutex = Mutex()

    // Fork: a list opened from a gallery has its own filters, see Settings.linkedLanguageFilter
    private val languagePref = if (fromGallery) Settings.linkedLanguageFilter else Settings.languageFilter
    private val hideFavoritedPref = if (fromGallery) Settings.linkedHideFavorited else Settings.hideFavoritedInLists
    private val onlyFavoritedPref = if (fromGallery) Settings.linkedOnlyFavorited else Settings.onlyFavoritedInLists

    private fun currentFavoritedFilter() = FavoritedFilter.of(
        hideFavorited = hideFavoritedPref.value,
        onlyFavorited = onlyFavoritedPref.value,
    )

    val urlBuilder by savedStateHandle.saved(MutableStateSerializer()) {
        // Fork: the language filter ("汉" / crossed "汉") of when the list opened
        mutableStateOf(lub.withLanguageFilter(languagePref.value))
    }

    // Fork: the favorite filter used by the pages loaded last; the screen reloads when the setting differs, also
    // when it changed on another list while this one was in the back stack
    @Volatile
    var favoritedFilterApplied: FavoritedFilter? = null
        private set

    // Fork: the searches on PandaChika and 紳士漫畫 of the pages loaded, see BackupMerger
    @Volatile
    private var backups: List<Pair<SearchSite, BackupMerger<*>>> = emptyList()

    // Fork: how far the new search has got, shown below its loading indicator, see SearchProgress
    val searchProgress = mutableStateOf<SearchProgress?>(null)

    // Fork: 紳士漫畫 asked for its check in this search, so its albums are not in the results, see ui/WnacgCheck.kt
    val wnacgBlocked = mutableStateOf(false)

    // Fork: skipping a run of favorites only, shown at the end of the list, see FavoritedGap
    val favoritedGapProgress = mutableStateOf<FavoritedGapProgress?>(null)

    // Use a smaller prefetch distance to avoid prepending an additional page after jumping
    val data = Pager(PagingConfig(25, prefetchDistance = 20)) {
        object : PagingSource<String, BaseGalleryInfo>() {
            // Fork: the runs of favorites only of this search, see FavoritedGap
            private val gap = FavoritedGap(onProgress = { favoritedGapProgress.value = it })

            override fun getRefreshKey(state: PagingState<String, BaseGalleryInfo>): String? = null
            override suspend fun load(params: LoadParams<String>) = withIOContext {
                val urlBuilder = urlBuilder.value
                if (urlBuilder.mode == MODE_TOPLIST) {
                    // TODO: Since we know total pages, let pager support jump
                    var key: Int
                    val url = mutex.withLock {
                        with(urlBuilder) {
                            params.key?.let { page = it.toInt() }
                            key = page
                            build()
                        }
                    }
                    runSuspendCatching {
                        var result = EhEngine.getGalleryList(url)
                        // Fork: filter by favorite status; an empty filtered page goes on to the page after it
                        // (before it when prepending), as an empty page ended the list
                        val filter = currentFavoritedFilter()
                        favoritedFilterApplied = filter
                        if (filter != FavoritedFilter.ALL) {
                            val forward = params !is LoadParams.Prepend
                            var skipped = 0
                            var shown = result.filterByFavorite(filter)
                            while (shown.galleryInfoList.isEmpty() && skipped < MAX_SKIPPED_FAVORITED_PAGES) {
                                val other = if (forward) key + 1 else key - 1
                                if (other < 1 || other > TOPLIST_PAGES) break
                                key = other
                                val otherUrl = mutex.withLock {
                                    with(urlBuilder) {
                                        page = other
                                        build()
                                    }
                                }
                                result = EhEngine.getGalleryList(otherUrl)
                                shown = result.filterByFavorite(filter)
                                skipped++
                            }
                            result = shown
                        }
                        result
                    }.foldToLoadResult { result ->
                        val prev = (key - 1).takeIf { it > 0 }
                        val next = (key + 1).takeIf { it <= TOPLIST_PAGES }
                        LoadResult.Page(result.galleryInfoList, prev?.toString(), next?.toString())
                    }
                } else {
                    // Fork: the galleries PandaChika keeps and the albums of 紳士漫畫 for the search, between those of
                    // E-Hentai, see BackupMerger. A refresh is a new search, or the same from its start
                    if (params is LoadParams.Refresh) {
                        wnacgBlocked.value = false
                        // 紳士漫畫 first: PandaChika leaves out the works it has (mostly Chinese translations)
                        val wnacg = wnacgMerger(urlBuilder, ::currentFavoritedFilter) { wnacgBlocked.value = true }
                        backups = listOfNotNull(
                            wnacg?.let { SearchSite.Wnacg to it },
                            PandaChaikaMerger.of(urlBuilder, ::currentFavoritedFilter) { wnacg?.fetchedTitles().orEmpty() }
                                ?.let { SearchSite.PandaChaika to it },
                        )
                    }
                    val mergers = backups
                    // Fork: after the last page of E-Hentai, the pages of the other sites alone, see BackupMerger.mergeRest
                    if (params is LoadParams.Append && params.key.startsWith(REST_KEY)) {
                        return@withIOContext runSuspendCatching {
                            val rest = mergers.map { (site, merger) -> searchingOn(site) { merger.mergeRest() } }
                            BackupMerger.newestFirst(rest)
                        }.foldToLoadResult { rest ->
                            val page = params.key.removePrefix(REST_KEY).toInt()
                            LoadResult.Page(rest, null, restKey(mergers, page + 1))
                        }
                    }
                    // Fork: a new search shows how far it has got, see SearchProgress
                    val progress = if (params is LoadParams.Refresh) {
                        SearchProgress(listOf(SearchSite.EHentai) + mergers.map { it.first }).also { searchProgress.value = it }
                    } else {
                        null
                    }
                    val url = mutex.withLock {
                        with(urlBuilder) {
                            when (params) {
                                is LoadParams.Prepend -> setIndex(params.key, isNext = false)
                                is LoadParams.Append -> setIndex(params.key, isNext = true)
                                is LoadParams.Refresh -> params.key?.let { setIndex(it, false) }
                            }
                            build()
                        }
                    }
                    runSuspendCatching {
                        withContext(progress ?: EmptyCoroutineContext) {
                            // Fork: without a hit on E-Hentai, PandaChika or 紳士漫畫 may have some
                            var noHits: NoHitsFoundException? = null
                            // Fork: filter by favorite status; empty filtered pages advance forward/backward
                            val filter = currentFavoritedFilter()
                            favoritedFilterApplied = filter
                            // Fork: the pages of E-Hentai fetched for this load, see SearchProgress
                            var ehPages = 0
                            suspend fun reportEhPage() = searchingOn(SearchSite.EHentai) {
                                ehPages++
                                reportSearchStatus(SiteStatus.Fetching(ehPages, skippingFavorited = ehPages > 1 && filter == FavoritedFilter.UNFAVORITED_ONLY))
                            }
                            suspend fun fetchAsked() = try {
                                reportEhPage()
                                EhEngine.getGalleryList(url)
                            } catch (e: NoHitsFoundException) {
                                if (mergers.isEmpty() || params !is LoadParams.Refresh) throw e
                                noHits = e
                                GalleryListResult(null, null, mutableListOf())
                            }
                            var result = if (filter == FavoritedFilter.UNFAVORITED_ONLY && params !is LoadParams.Prepend) {
                                // Forward when hiding favorited: days of favorites only pause the list, see FavoritedGap
                                gap.load(params.key) { cursor ->
                                    if (cursor == null) {
                                        fetchAsked()
                                    } else {
                                        val nextUrl = mutex.withLock {
                                            with(urlBuilder) {
                                                setIndex(cursor, isNext = true)
                                                build()
                                            }
                                        }
                                        try {
                                            reportEhPage()
                                            EhEngine.getGalleryList(nextUrl)
                                        } catch (_: NoHitsFoundException) {
                                            GalleryListResult(null, null, mutableListOf())
                                        }
                                    }
                                }
                            } else {
                                fetchAsked()
                            }
                            if (filter == FavoritedFilter.FAVORITED_ONLY || (filter == FavoritedFilter.UNFAVORITED_ONLY && params is LoadParams.Prepend)) {
                                val forward = params !is LoadParams.Prepend
                                var skipped = 0
                                var shown = result.filterByFavorite(filter)
                                while (shown.galleryInfoList.isEmpty() && skipped < MAX_SKIPPED_FAVORITED_PAGES) {
                                    val key = (if (forward) result.next else result.prev) ?: break
                                    val nextUrl = mutex.withLock {
                                        with(urlBuilder) {
                                            setIndex(key, isNext = forward)
                                            build()
                                        }
                                    }
                                    result = try {
                                        reportEhPage()
                                        EhEngine.getGalleryList(nextUrl)
                                    } catch (_: NoHitsFoundException) {
                                        GalleryListResult(null, null, mutableListOf())
                                    }
                                    shown = result.filterByFavorite(filter)
                                    skipped++
                                }
                                result = shown
                            }
                            progress?.update(SearchSite.EHentai, SiteStatus.Done(result.galleryInfoList.size))
                            // Fork: listed by E-Hentai, not removed: no badge
                            RestoredGalleries.listed(result.galleryInfoList.map { it.gid })
                            if (mergers.isNotEmpty()) {
                                val load = when (params) {
                                    is LoadParams.Refresh -> BackupMerger.Load.Refresh
                                    is LoadParams.Append -> BackupMerger.Load.Append
                                    is LoadParams.Prepend -> BackupMerger.Load.Prepend
                                }
                                // Each between those listed so far: PandaChika leaves out the works 紳士漫畫 added
                                var merged: List<BaseGalleryInfo> = result.galleryInfoList
                                // A failure of the other site never takes the page of E-Hentai with it
                                mergers.forEach { (site, merger) ->
                                    val page = merged
                                    merged = runSuspendCatching { searchingOn(site) { merger.merge(load, params.key, page, result.prev, result.next) } }
                                        .onFailure {
                                            logcat(it)
                                            progress?.update(site, SiteStatus.Failed(blocked = false))
                                        }
                                        .getOrDefault(page)
                                    if (progress != null && progress.statusOf(site) !is SiteStatus.Failed) {
                                        progress.update(site, SiteStatus.Done(merged.size - page.size))
                                    }
                                    if (site == SearchSite.Wnacg && wnacgBlocked.value) progress?.update(site, SiteStatus.Failed(blocked = true))
                                }
                                result = result.copy(galleryInfoList = merged.toMutableList())
                                // The other sites have more than the last page of E-Hentai fetched of them
                                if (result.next == null) restKey(mergers, 1)?.let { result = result.copy(next = it) }
                            }
                            noHits?.let { if (result.galleryInfoList.isEmpty()) throw it }
                            result
                        }
                    }.foldToLoadResult { result ->
                        LoadResult.Page(result.galleryInfoList, result.prev, result.next)
                    }
                }
            }
        }
    }.flow.cachedIn(viewModelScope)
}

// Fork: the key of the [page]th page (from 1) of the other sites alone after the last page of E-Hentai, not one of its
// keys (gids); null when none of [mergers] has more, see BackupMerger.mergeRest
private const val REST_KEY = "rest:"

private fun restKey(mergers: List<Pair<SearchSite, BackupMerger<*>>>, page: Int) =
    "$REST_KEY$page".takeIf { mergers.any { it.second.hasRest() } }
