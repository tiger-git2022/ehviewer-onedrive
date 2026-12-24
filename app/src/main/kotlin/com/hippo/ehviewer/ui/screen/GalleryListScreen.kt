package com.hippo.ehviewer.ui.screen

import android.content.Context
import android.view.ViewConfiguration
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.LastPage
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Reorder
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.fork.SwipeToDismissBox
import androidx.compose.material3.fork.SwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import arrow.core.raise.ensure
import arrow.core.raise.ensureNotNull
import com.ehviewer.core.database.model.QuickSearch
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.FAB_ANIMATE_TIME
import com.ehviewer.core.ui.component.FabLayout
import com.ehviewer.core.ui.component.FastScrollLazyColumn
import com.ehviewer.core.ui.component.LocalSideSheetState
import com.ehviewer.core.ui.component.ProvideSideSheetContent
import com.ehviewer.core.ui.icons.EhIcons
import com.ehviewer.core.ui.icons.filled.GoTo
import com.ehviewer.core.ui.util.Await
import com.ehviewer.core.ui.util.HapticFeedbackType
import com.ehviewer.core.ui.util.asyncState
import com.ehviewer.core.ui.util.rememberHapticFeedback
import com.ehviewer.core.ui.util.thenIf
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.onEachLatest
import com.ehviewer.core.util.withUIContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState
import com.hippo.ehviewer.client.EhTagDatabase
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_IMAGE_SEARCH
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_NORMAL
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_SUBSCRIPTION
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_TAG
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_TOPLIST
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_UPLOADER
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_WHATS_HOT
import com.hippo.ehviewer.client.parser.GalleryDetailUrlParser
import com.hippo.ehviewer.client.parser.GalleryPageUrlParser
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.sync.OneDriveClient
import com.hippo.ehviewer.sync.OneDriveSyncState
import com.hippo.ehviewer.ui.DrawerHandle
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.WnacgCheck
import com.hippo.ehviewer.ui.wnacgCheckUrl
import com.hippo.ehviewer.ui.awaitSelectDate
import com.hippo.ehviewer.ui.destinations.ProgressScreenDestination
import com.hippo.ehviewer.ui.doGalleryInfoAction
import com.hippo.ehviewer.ui.main.AdvancedSearchOption
import com.hippo.ehviewer.ui.main.ChineseOnlyButton
import com.hippo.ehviewer.ui.main.GalleryInfoGridItem
import com.hippo.ehviewer.ui.main.GalleryInfoListItem
import com.hippo.ehviewer.ui.main.GalleryList
import com.hippo.ehviewer.ui.main.HideFavoritedButton
import com.hippo.ehviewer.ui.main.OneDriveSyncIcon
import com.hippo.ehviewer.ui.main.SearchFilter
import com.hippo.ehviewer.ui.main.soloSearchCategory
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.awaitConfirmationOrCancel
import com.hippo.ehviewer.ui.tools.awaitInputText
import com.hippo.ehviewer.ui.tools.awaitInputTextWithCheckBox
import com.hippo.ehviewer.ui.tools.rememberMutableStateInDataStore
import com.hippo.ehviewer.util.FavouriteStatusRouter
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import com.ramcosta.composedestinations.spec.Direction
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import moe.tarsin.navigate
import moe.tarsin.snackbar
import moe.tarsin.string
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.HomePageScreen(navigator: DestinationsNavigator) = GalleryListScreen(ListUrlBuilder(), navigator)

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.SubscriptionScreen(navigator: DestinationsNavigator) = GalleryListScreen(ListUrlBuilder(MODE_SUBSCRIPTION), navigator)

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.WhatshotScreen(navigator: DestinationsNavigator) = GalleryListScreen(ListUrlBuilder(MODE_WHATS_HOT), navigator)

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.ToplistScreen(navigator: DestinationsNavigator) = GalleryListScreen(ListUrlBuilder(MODE_TOPLIST, keyword = Settings.recentToplist), navigator)

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.GalleryListScreen(
    lub: ListUrlBuilder,
    navigator: DestinationsNavigator,
    // Fork: opened from a gallery (a tag, the uploader, the same title…): the second set of filters, see Settings
    fromGallery: Boolean = false,
    viewModel: GalleryListViewModel = viewModel { GalleryListViewModel(lub, fromGallery, createSavedStateHandle()) },
) = Screen(navigator, recordsGlass = true) {
    val languagePref = if (fromGallery) Settings.linkedLanguageFilter else Settings.languageFilter
    val hideFavoritedPref = if (fromGallery) Settings.linkedHideFavorited else Settings.hideFavoritedInLists
    val onlyFavoritedPref = if (fromGallery) Settings.linkedOnlyFavorited else Settings.onlyFavoritedInLists
    val searchFieldState = rememberTextFieldState()
    var urlBuilder by viewModel.urlBuilder
    var searchBarExpanded by rememberSaveable { mutableStateOf(false) }
    var searchBarOffsetY by rememberSaveable { mutableIntStateOf(0) }
    var fabExpanded by remember { mutableStateOf(false) }
    var fabHidden by remember { mutableStateOf(false) }

    val animateItems by Settings.animateItems.collectAsState()

    var category by rememberMutableStateInDataStore("SearchCategory") { EhUtils.ALL_CATEGORY }
    var advancedSearchOption by rememberMutableStateInDataStore("AdvancedSearchOption") { AdvancedSearchOption() }

    DrawerHandle(!searchBarExpanded)

    // Fork: the category this page searches alone after a long press, not picked, see soloSearchCategory
    var pageSoloCategory by rememberSaveable { mutableIntStateOf(EhUtils.NONE) }

    LaunchedEffect(urlBuilder) {
        // Fork: the long press is taken by the page that shows its search, a page opened later keeps its category
        if (soloSearchCategory != EhUtils.NONE && urlBuilder.category == soloSearchCategory) pageSoloCategory = soloSearchCategory
        soloSearchCategory = EhUtils.NONE
        if (urlBuilder.category != EhUtils.NONE && urlBuilder.category != pageSoloCategory) category = urlBuilder.category
        val keyword = urlBuilder.keyword?.let { keyword ->
            when (urlBuilder.mode) {
                MODE_UPLOADER -> "uploader:\"$keyword\""
                MODE_TAG -> {
                    val value = keyword.substringAfter(':')
                    if (value.any { it.code > 0x7f }) value else wrapTagKeyword(keyword)
                }
                MODE_TOPLIST -> ""
                else -> keyword
            }
        }.orEmpty()
        searchFieldState.setTextAndPlaceCursorAtEnd(keyword)
    }

    val density = LocalDensity.current
    val positionalThreshold = SwipeToDismissBoxDefaults.positionalThreshold
    val listState = rememberLazyGridState()
    val gridState = rememberLazyStaggeredGridState()
    val isTopList = remember(urlBuilder) { urlBuilder.mode == MODE_TOPLIST }
    val ehHint = stringResource(R.string.gallery_list_search_bar_hint_e_hentai)
    val exHint = stringResource(R.string.gallery_list_search_bar_hint_exhentai)
    val searchBarHint by rememberUpdatedState(if (EhUtils.isExHentai) exHint else ehHint)
    val suitableTitle = getSuitableTitleForUrlBuilder(urlBuilder)
    val data = viewModel.data.collectAsLazyPagingItems()
    ReportDrawnWhen { data.loadState.refresh !is LoadState.Loading }
    FavouriteStatusRouter.Observe(data)
    val listMode by Settings.listMode.collectAsState()

    val entries = stringArrayResource(id = com.hippo.ehviewer.R.array.toplist_entries)
    val values = stringArrayResource(id = com.hippo.ehviewer.R.array.toplist_values)
    val toplists = remember { entries zip values }
    val quickSearchName = getSuitableTitleForUrlBuilder(urlBuilder, false)
    var saveProgress by Settings.qSSaveProgress.asMutableState()
    // Fork: the language filter changes at once and is stored after: DataStore stores a change a moment later, and a
    // search right after tapping "汉" took the language from before
    val languageSetting by languagePref.collectAsState()
    var languageFilter by remember { mutableIntStateOf(languageSetting) }
    LaunchedEffect(languageSetting) { languageFilter = languageSetting }
    LaunchedEffect(Unit) { snapshotFlow { languageFilter }.drop(1).collect { languagePref.value = it } }
    // Fork: hiding/showing only favorited galleries reloads the list from the first page when the pages loaded used
    // another setting: toggled here, or on another list meanwhile. The state reads the setting once stored, as the pager does
    val hideFavorited by hideFavoritedPref.collectAsState()
    val onlyFavorited by onlyFavoritedPref.collectAsState()
    val favoritedFilter = FavoritedFilter.of(hideFavorited = hideFavorited, onlyFavorited = onlyFavorited)
    LaunchedEffect(favoritedFilter) {
        val applied = viewModel.favoritedFilterApplied
        if (applied != null && applied != favoritedFilter) {
            urlBuilder.setRange(0)
            data.refresh()
        }
    }
    // Fork: 紳士漫畫 asked for its check while searching: told once, passed in a page of the app, then searched again
    val wnacgBlocked by viewModel.wnacgBlocked
    var wnacgCheck by remember { mutableStateOf(false) }
    val wnacgBlockedText = stringResource(R.string.wnacg_search_blocked)
    val wnacgOpen = stringResource(R.string.chapter_wnacg_open)
    LaunchedEffect(wnacgBlocked) {
        if (wnacgBlocked && snackbar(wnacgBlockedText, wnacgOpen, withDismissAction = true) == SnackbarResult.ActionPerformed) {
            wnacgCheck = true
        }
    }
    if (wnacgCheck) {
        WnacgCheck(
            url = wnacgCheckUrl(null),
            onCancel = { wnacgCheck = false },
            onDone = {
                wnacgCheck = false
                data.refresh()
            },
        )
    }

    fun getFirstVisibleItemIndex() = if (listMode == 0) {
        listState.firstVisibleItemIndex
    } else {
        gridState.firstVisibleItemIndex
    }

    if (isTopList) {
        ProvideSideSheetContent { sheetState ->
            TopAppBar(
                title = { Text(text = stringResource(id = R.string.toplist)) },
                windowInsets = WindowInsets(),
                colors = topBarOnDrawerColor(),
            )
            toplists.forEach { (name, keyword) ->
                ListItem(
                    modifier = Modifier.padding(horizontal = 4.dp).clip(CardDefaults.shape).clickable {
                        Settings.recentToplist = keyword
                        urlBuilder = ListUrlBuilder(MODE_TOPLIST, keyword = keyword)
                        data.refresh()
                        fabHidden = false
                        launch { sheetState.close() }
                    },
                    colors = listItemOnDrawerColor(urlBuilder.keyword == keyword),
                    content = { Text(text = name) },
                )
            }
        }
    } else {
        ProvideSideSheetContent { sheetState ->
            val quickSearchList = remember { mutableStateListOf<QuickSearch>() }
            LaunchedEffect(Unit) {
                val list = EhDB.getAllQuickSearch()
                quickSearchList.addAll(list)
            }
            TopAppBar(
                title = { Text(text = stringResource(id = R.string.quick_search)) },
                colors = topBarOnDrawerColor(),
                actions = {
                    IconButton(
                        onClick = {
                            launch {
                                awaitConfirmationOrCancel(title = R.string.quick_search, showCancelButton = false) {
                                    Text(text = stringResource(id = R.string.add_quick_search_tip))
                                }
                            }
                        },
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Default.Help,
                            contentDescription = stringResource(id = R.string.readme),
                        )
                    }
                    val invalidImageQuickSearch = stringResource(R.string.image_search_not_quick_search)
                    val nameEmpty = stringResource(R.string.name_is_empty)
                    val dupName = stringResource(R.string.duplicate_name)
                    IconButton(
                        onClick = {
                            launch {
                                if (urlBuilder.mode == MODE_IMAGE_SEARCH) {
                                    snackbar(invalidImageQuickSearch)
                                } else {
                                    // itemCount == 0 is treated as error, so no need to check here
                                    val firstItem = data.itemSnapshotList.items[getFirstVisibleItemIndex()]
                                    val next = firstItem.gid + 1
                                    quickSearchList.fastForEach { q ->
                                        if (urlBuilder.equalsQuickSearch(q)) {
                                            val nextStr = q.name.substringAfterLast('@', "")
                                            if (nextStr.toLongOrNull() == next) {
                                                snackbar(string(R.string.duplicate_quick_search, q.name))
                                                return@launch
                                            }
                                        }
                                    }
                                    awaitInputTextWithCheckBox(
                                        initial = quickSearchName ?: urlBuilder.keyword.orEmpty(),
                                        title = R.string.add_quick_search_dialog_title,
                                        hint = R.string.quick_search,
                                        checked = saveProgress,
                                        checkBoxText = R.string.save_progress,
                                    ) { input, checked ->
                                        var text = input.trim()
                                        ensure(text.isNotBlank()) { nameEmpty }
                                        if (checked) text += "@$next"
                                        ensure(quickSearchList.none { it.name == text }) { dupName }
                                        val quickSearch = urlBuilder.toQuickSearch(text)
                                        quickSearch.position = quickSearchList.size
                                        // Insert to DB first to update the id
                                        EhDB.insertQuickSearch(quickSearch)
                                        quickSearchList.add(quickSearch)
                                        saveProgress = checked
                                    }
                                }
                            }
                        },
                        shapes = IconButtonDefaults.shapes(),
                        enabled = data.loadState.isIdle,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(id = R.string.add),
                        )
                    }
                },
                windowInsets = WindowInsets(),
            )
            Box(modifier = Modifier.fillMaxSize()) {
                val dialogState by rememberUpdatedState(contextOf<DialogState>())
                val quickSearchListState = rememberLazyListState()
                val hapticFeedback = rememberHapticFeedback()
                val reorderableLazyListState = rememberReorderableLazyListState(quickSearchListState) { from, to ->
                    quickSearchList.apply { add(to.index, removeAt(from.index)) }
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.MOVE)
                }
                var fromIndex by remember { mutableIntStateOf(-1) }
                FastScrollLazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
                    state = quickSearchListState,
                    contentPadding = WindowInsets.systemBars.only(WindowInsetsSides.Bottom).asPaddingValues(),
                ) {
                    itemsIndexed(quickSearchList, key = { _, item -> item.id!! }) { itemIndex, item ->
                        val index by rememberUpdatedState(itemIndex)
                        ReorderableItem(
                            reorderableLazyListState,
                            item.id!!,
                            animateItemModifier = Modifier.thenIf(animateItems) { animateItem() },
                        ) { isDragging ->
                            // Not using rememberSwipeToDismissBoxState to prevent LazyColumn from reusing it
                            // SQLite may reuse ROWIDs from previously deleted rows so they'll have the same key
                            val dismissState = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, positionalThreshold) }
                            SwipeToDismissBox(
                                state = dismissState,
                                backgroundContent = {},
                                enableDismissFromStartToEnd = false,
                                onDismiss = {
                                    dialogState.runCatching {
                                        awaitConfirmationOrCancel(confirmText = R.string.delete) {
                                            Text(text = stringResource(R.string.delete_quick_search, item.name))
                                        }
                                    }.onSuccess {
                                        EhDB.deleteQuickSearch(item)
                                        with(quickSearchList) {
                                            subList(index + 1, size).forEach {
                                                it.position--
                                            }
                                            removeAt(index)
                                        }
                                    }.onFailure {
                                        dismissState.reset()
                                    }
                                },
                            ) {
                                val elevation by animateDpAsState(
                                    if (isDragging) {
                                        8.dp // md.sys.elevation.level4
                                    } else {
                                        1.dp // md.sys.elevation.level1
                                    },
                                    label = "elevation",
                                )
                                ListItem(
                                    modifier = Modifier.clip(CardDefaults.shape).clickable {
                                        if (urlBuilder.mode == MODE_WHATS_HOT) {
                                            val builder = ListUrlBuilder(item).apply {
                                                language = languageFilter
                                            }
                                            navigate(builder.asDst())
                                        } else {
                                            urlBuilder = ListUrlBuilder(item).apply {
                                                language = languageFilter
                                            }
                                            data.refresh()
                                            fabHidden = false
                                        }
                                        launch { sheetState.close() }
                                    },
                                    shadowElevation = drawerItemShadow(elevation),
                                    headlineContent = {
                                        Text(text = item.name)
                                    },
                                    trailingContent = {
                                        IconButton(
                                            onClick = {},
                                            shapes = IconButtonDefaults.shapes(),
                                            modifier = Modifier.draggableHandle(
                                                onDragStarted = {
                                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.START)
                                                    fromIndex = index
                                                },
                                                onDragStopped = {
                                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.END)
                                                    if (fromIndex != -1) {
                                                        if (fromIndex != index) {
                                                            val range = if (fromIndex < index) fromIndex..index else index..fromIndex
                                                            val toUpdate = quickSearchList.slice(range)
                                                            toUpdate.zip(range).forEach { it.first.position = it.second }
                                                            launchIO { EhDB.updateQuickSearch(toUpdate) }
                                                        }
                                                        fromIndex = -1
                                                    }
                                                },
                                            ),
                                        ) {
                                            Icon(imageVector = Icons.Default.Reorder, contentDescription = null)
                                        }
                                    },
                                    colors = listItemOnDrawerColor(false),
                                )
                            }
                        }
                    }
                }
                Await({ delay(200) }) {
                    if (quickSearchList.isEmpty()) {
                        Text(
                            text = stringResource(id = R.string.quick_search_tip),
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
            }
        }
    }

    val openGalleryKeyword = stringResource(R.string.gallery_list_search_bar_open_gallery)
    abstract class UrlSuggestion : Suggestion() {
        override val keyword = openGalleryKeyword
        override val canOpenDirectly = true
        override fun onClick() = navigate(destination)
        abstract val destination: Direction
    }

    class GalleryDetailUrlSuggestion(gid: Long, token: String) : UrlSuggestion() {
        override val destination = gid asDstWith token
    }

    class GalleryPageUrlSuggestion(gid: Long, pToken: String, page: Int) : UrlSuggestion() {
        override val destination = ProgressScreenDestination(gid, pToken, page)
    }

    // Fork: onlyCategory, a category searched alone by a long press, see soloSearchCategory
    fun onApplySearch(query: String, onlyCategory: Int = EhUtils.NONE) = launchIO {
        soloSearchCategory = onlyCategory
        if (onlyCategory == EhUtils.NONE) pageSoloCategory = EhUtils.NONE
        val builder = ListUrlBuilder()
        val oldMode = urlBuilder.mode
        // If it's MODE_SUBSCRIPTION, keep it
        val newMode = if (oldMode == MODE_SUBSCRIPTION) MODE_SUBSCRIPTION else MODE_NORMAL
        builder.mode = newMode
        builder.keyword = query
        builder.category = if (onlyCategory != EhUtils.NONE) onlyCategory else category
        builder.language = languageFilter
        builder.advanceSearch = advancedSearchOption.advanceSearch
        builder.minRating = advancedSearchOption.minRating
        builder.pageFrom = advancedSearchOption.fromPage
        builder.pageTo = advancedSearchOption.toPage
        when (oldMode) {
            MODE_TOPLIST, MODE_WHATS_HOT -> {
                // Wait for search view to hide
                delay(300)
                withUIContext { navigate(builder.asDst()) }
            }
            else -> {
                urlBuilder = builder
                data.refresh()
            }
        }
    }

    SearchBarScreen(
        onApplySearch = { onApplySearch(it) },
        expanded = searchBarExpanded,
        onExpandedChange = {
            searchBarExpanded = it
            fabHidden = it
        },
        title = suitableTitle,
        searchFieldHint = searchBarHint,
        searchFieldState = searchFieldState,
        suggestionProvider = {
            GalleryDetailUrlParser.parse(it, false)?.run {
                [GalleryDetailUrlSuggestion(gid, token)]
            } ?: GalleryPageUrlParser.parse(it, false)?.run {
                [GalleryPageUrlSuggestion(gid, pToken, page)]
            }.orEmpty()
        },
        localSearch = false,
        searchBarOffsetY = { searchBarOffsetY },
        // Fork
        showSyncProgress = true,
        // Fork: a keyword search clears from the collapsed bar; tag, uploader and image searches are pages of their own
        onClearSearch = if ((urlBuilder.mode == MODE_NORMAL || urlBuilder.mode == MODE_SUBSCRIPTION) && !urlBuilder.keyword.isNullOrEmpty()) {
            {
                // From the first page
                urlBuilder = urlBuilder.copy(keyword = null).apply { setRange(0) }
                data.refresh()
            }
        } else {
            null
        },
        // Fork: "汉" / crossed "汉" while typing too: the search takes the language filter it sets
        expandedTrailingIcon = {
            ChineseOnlyButton(
                language = languageFilter,
                onLanguageChange = { languageFilter = it },
            )
        },
        trailingIcon = {
            val oneDriveAccount by OneDriveSyncState.accountId.collectAsState()
            if (OneDriveClient.isSupported && oneDriveAccount != null) {
                // Fork: the OneDrive sync state takes the place of the quick search button, which stays a swipe
                // from the right edge away
                OneDriveSyncIcon()
            } else {
                val sheetState = LocalSideSheetState.current
                IconButton(onClick = { launch { sheetState.open() } }, shapes = IconButtonDefaults.shapes()) {
                    Icon(imageVector = Icons.Outlined.Bookmarks, contentDescription = stringResource(id = R.string.quick_search))
                }
            }
            // Fork: tap hides favorited, long press shows favorited only; the list reloads once stored (see above)
            HideFavoritedButton(
                filter = favoritedFilter,
                onFilterChange = { filter ->
                    Settings.setFavoritedFilter(
                        fromGallery = fromGallery,
                        hideFavorited = filter == FavoritedFilter.UNFAVORITED_ONLY,
                        onlyFavorited = filter == FavoritedFilter.FAVORITED_ONLY,
                    )
                },
            )
            // Fork: tap for Chinese only, long press for non-Chinese only, refreshing the list
            val filterable = urlBuilder.mode.let { it == MODE_NORMAL || it == MODE_SUBSCRIPTION || it == MODE_TAG || it == MODE_UPLOADER }
            ChineseOnlyButton(
                // The language of this list, which may differ from the setting when another list changed it
                language = urlBuilder.language,
                onLanguageChange = { language ->
                    // The setting reads back its old value until the next recomposition, so the list takes the new
                    // value itself; reading the setting here left the list unchanged until a second tap
                    languageFilter = language
                    // From the first page
                    urlBuilder = urlBuilder.copy(language = language).apply { setRange(0) }
                    data.refresh()
                },
                // What's hot, toplists and image search have no language
                enabled = filterable,
            )
        },
        filter = {
            SearchFilter(
                category = category,
                onCategoryChange = { category = it },
                language = languageFilter,
                onLanguageChange = { languageFilter = it },
                advancedOption = advancedSearchOption,
                onAdvancedOptionChange = { advancedSearchOption = it },
                // Fork: the search as it is, with this category alone; the categories picked stay
                onCategoryLongClick = { bit ->
                    searchBarExpanded = false
                    fabHidden = false
                    val query = searchFieldState.text.trim().replace(Regex("\\s+"), " ")
                    onApplySearch(closeTagQuotes(query), onlyCategory = bit)
                },
            )
        },
    ) { contentPadding ->
        val height by collectListThumbSizeAsState()
        val showPages by Settings.showGalleryPages.collectAsState()
        val showProgress by Settings.showReadingProgress.collectAsState()
        val topPaddingPx by rememberUpdatedState(with(density) { contentPadding.calculateTopPadding().roundToPx() })
        val searchBarConnection = remember {
            val slop = ViewConfiguration.get(contextOf<Context>()).scaledTouchSlop
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    val dy = -consumed.y
                    if (dy >= slop) {
                        fabHidden = true
                    } else if (dy <= -slop / 2) {
                        fabHidden = false
                    }
                    searchBarOffsetY = (searchBarOffsetY - dy).roundToInt().coerceIn(-topPaddingPx, 0)
                    return Offset.Zero // We never consume it
                }
            }
        }
        GalleryList(
            data = data,
            // Fork: skipping a run of favorites only, see FavoritedGap
            favoritedGapProgress = { viewModel.favoritedGapProgress.value },
            // Fork: how far a new search has got, see SearchProgressList
            searchProgress = { viewModel.searchProgress.value },
            contentModifier = Modifier.nestedScroll(searchBarConnection),
            contentPadding = contentPadding,
            listMode = listMode,
            detailListState = listState,
            detailItemContent = { info ->
                GalleryInfoListItem(
                    onClick = { navigate(info.asDst()) },
                    onLongClick = { launch { doGalleryInfoAction(info) } },
                    info = info,
                    showPages = showPages,
                    showProgress = showProgress,
                    modifier = Modifier.height(height),
                )
            },
            thumbListState = gridState,
            thumbItemContent = { info ->
                GalleryInfoGridItem(
                    onClick = { navigate(info.asDst()) },
                    onLongClick = { launch { doGalleryInfoAction(info) } },
                    info = info,
                    showPages = showPages,
                    showProgress = showProgress,
                )
            },
            searchBarOffsetY = { searchBarOffsetY },
            onRefresh = {
                urlBuilder.setRange(0)
                data.refresh()
            },
            onLoading = { searchBarOffsetY = 0 },
        )
    }

    val gotoTitle = stringResource(R.string.go_to)
    val invalidNum = stringResource(R.string.error_invalid_number)
    val outOfRange = stringResource(R.string.error_out_of_range)

    val hideFab by asyncState(
        produce = { fabHidden },
        transform = {
            onEachLatest { hide ->
                if (!hide) delay(FAB_ANIMATE_TIME.toLong())
            }
        },
    )

    FabLayout(
        hidden = hideFab,
        expanded = fabExpanded,
        onExpandChanged = { fabExpanded = it },
        autoCancel = true,
    ) {
        if (urlBuilder.mode in [MODE_NORMAL, MODE_UPLOADER, MODE_TAG]) {
            onClick(Icons.Default.Shuffle) {
                urlBuilder.setRange(Random.nextInt(100))
                data.refresh()
            }
        }
        onClick(Icons.Default.Refresh) {
            urlBuilder.setRange(0)
            data.refresh()
        }
        if (urlBuilder.mode != MODE_WHATS_HOT) {
            onClick(EhIcons.Default.GoTo) {
                if (isTopList) {
                    val hint = string(R.string.go_to_hint, urlBuilder.page, TOPLIST_PAGES)
                    val text = awaitInputText(title = gotoTitle, hint = hint, isNumber = true) { oriText ->
                        val goto = ensureNotNull(oriText.trim().toIntOrNull()) { invalidNum }
                        ensure(goto in 1..TOPLIST_PAGES) { outOfRange }
                    }
                    urlBuilder.page = text.trim().toInt()
                } else {
                    val date = awaitSelectDate()
                    urlBuilder.setSeek(date)
                }
                data.refresh()
            }
            onClick(Icons.AutoMirrored.Default.LastPage) {
                if (isTopList) {
                    urlBuilder.page = TOPLIST_PAGES
                } else {
                    urlBuilder.setIndex("1", false)
                }
                data.refresh()
            }
        }
    }
}

const val TOPLIST_PAGES = 200

@Composable
@Stable
context(_: Context)
private fun getSuitableTitleForUrlBuilder(urlBuilder: ListUrlBuilder, appName: Boolean = true): String? {
    val keyword = urlBuilder.keyword
    val category = urlBuilder.category
    val mode = urlBuilder.mode
    return if (mode == MODE_WHATS_HOT) {
        stringResource(R.string.whats_hot)
    } else if (!keyword.isNullOrEmpty()) {
        when (mode) {
            MODE_TOPLIST -> {
                when (keyword) {
                    "11" -> stringResource(R.string.toplist_alltime)
                    "12" -> stringResource(R.string.toplist_pastyear)
                    "13" -> stringResource(R.string.toplist_pastmonth)
                    "15" -> stringResource(R.string.toplist_yesterday)
                    else -> null
                }
            }
            MODE_TAG -> {
                val canTranslate = Settings.showTagTranslations.value && EhTagDatabase.translatable && EhTagDatabase.initialized
                wrapTagKeyword(keyword, canTranslate)
            }
            MODE_UPLOADER -> "uploader:\"$keyword\""
            else -> keyword
        }
    } else if (category == EhUtils.NONE && urlBuilder.advanceSearch == -1) {
        val appNameStr = stringResource(R.string.app_name)
        val homepageStr = stringResource(R.string.homepage)
        when (mode) {
            MODE_NORMAL -> if (appName) appNameStr else homepageStr
            MODE_SUBSCRIPTION -> stringResource(R.string.subscription)
            else -> null
        }
    } else if (category.countOneBits() == 1) {
        EhUtils.getCategory(category)
    } else {
        null
    }
}
