package com.hippo.ehviewer.ui.screen

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.text.parseAsHtml
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.cachedIn
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import arrow.core.partially1
import arrow.fx.coroutines.parMap
import arrow.fx.coroutines.parZip
import com.ehviewer.core.data.model.asGalleryDetail
import com.ehviewer.core.data.model.findBaseInfo
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.database.model.Filter
import com.ehviewer.core.database.model.FilterMode
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.GalleryComment
import com.ehviewer.core.model.GalleryDetail
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.model.GalleryInfo.Companion.LOCAL_FAVORITED
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.model.GalleryPreview
import com.ehviewer.core.model.GalleryTagGroup
import com.ehviewer.core.model.TagNamespace
import com.ehviewer.core.model.V2GalleryPreview
import com.ehviewer.core.model.VoteStatus
import com.ehviewer.core.ui.component.CrystalCard
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.ehviewer.core.ui.component.FilledTertiaryIconButton
import com.ehviewer.core.ui.component.GalleryDetailRating
import com.ehviewer.core.ui.component.GalleryRatingBar
import com.ehviewer.core.ui.icons.EhIcons
import com.ehviewer.core.ui.icons.filled.Magnet
import com.ehviewer.core.ui.util.LocalWindowSizeClass
import com.ehviewer.core.ui.util.TransitionsVisibilityScope
import com.ehviewer.core.ui.util.flattenForEach
import com.ehviewer.core.ui.util.isExpanded
import com.ehviewer.core.ui.util.rememberInVM
import com.ehviewer.core.util.async
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.launchUI
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.ehviewer.core.util.withUIContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhFilter.remember
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.exception.EhException
import com.hippo.ehviewer.client.exception.NoHathClientException
import com.hippo.ehviewer.coil.PrefetchAround
import com.hippo.ehviewer.coil.justDownload
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.ktbuilder.execute
import com.hippo.ehviewer.ktbuilder.executeIn
import com.hippo.ehviewer.ktbuilder.imageRequest
import com.hippo.ehviewer.restore.OversizedPandaPreviewItem
import com.hippo.ehviewer.restore.PandaChaikaPreviews
import com.hippo.ehviewer.restore.isRestored
import com.hippo.ehviewer.restore.restoredNote
import com.hippo.ehviewer.sync.MihonSearch
import com.hippo.ehviewer.translate.CommentTranslations
import com.hippo.ehviewer.anthology.AnthologyChapters
import com.hippo.ehviewer.anthology.AnthologyMatches
import com.hippo.ehviewer.anthology.isAnthologyChapter
import com.hippo.ehviewer.ui.GalleryInfoBottomSheet
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.ui.confirmRemoveDownload
import com.hippo.ehviewer.ui.cycleFavorite
import com.hippo.ehviewer.ui.destinations.AnthologyChaptersScreenDestination
import com.hippo.ehviewer.ui.destinations.GalleryCommentsScreenDestination
import com.hippo.ehviewer.ui.getFavoriteIcon
import com.hippo.ehviewer.ui.jumpToReaderByPage
import com.hippo.ehviewer.ui.main.ANTHOLOGY_LINK
import com.hippo.ehviewer.ui.main.ArchiveList
import com.hippo.ehviewer.ui.main.CommentFlight
import com.hippo.ehviewer.ui.main.CommentFlightCardSource
import com.hippo.ehviewer.ui.main.EhPreviewItem
import com.hippo.ehviewer.ui.main.GalleryCommentCard
import com.hippo.ehviewer.ui.main.GalleryDetailErrorTip
import com.hippo.ehviewer.ui.main.GalleryDetailHeaderCard
import com.hippo.ehviewer.ui.main.GalleryTags
import com.hippo.ehviewer.ui.main.PreviewRefetcher
import com.hippo.ehviewer.ui.main.ShapeLoadingIndicator
import com.hippo.ehviewer.ui.main.TagFlight
import com.hippo.ehviewer.ui.main.TorrentList
import com.hippo.ehviewer.ui.main.cardFlightHeaderTarget
import com.hippo.ehviewer.ui.main.commentFlightMoreButton
import com.hippo.ehviewer.ui.main.currentPageEntry
import com.hippo.ehviewer.ui.main.decorate
import com.hippo.ehviewer.ui.main.handleAnthologyLink
import com.hippo.ehviewer.ui.main.isCommentFlightSourceTransitioning
import com.hippo.ehviewer.ui.main.queryFlight
import com.hippo.ehviewer.ui.main.rememberAnthologyMarks
import com.hippo.ehviewer.ui.main.selectableSections
import com.hippo.ehviewer.ui.modifyFavorites
import com.hippo.ehviewer.ui.navToReader
import com.hippo.ehviewer.ui.openBrowser
import com.hippo.ehviewer.ui.startDownload
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.EhModalBottomSheet
import com.hippo.ehviewer.ui.tools.SelectTextDialog
import com.hippo.ehviewer.ui.tools.SelectableSection
import com.hippo.ehviewer.ui.tools.awaitConfirmationOrCancel
import com.hippo.ehviewer.ui.tools.awaitResult
import com.hippo.ehviewer.ui.tools.awaitSelectAction
import com.hippo.ehviewer.ui.tools.awaitSelectItem
import com.hippo.ehviewer.ui.tools.awaitSelectText
import com.hippo.ehviewer.ui.tools.dialog
import com.hippo.ehviewer.ui.tools.foldToLoadResult
import com.hippo.ehviewer.ui.tools.getClippedRefreshKey
import com.hippo.ehviewer.ui.tools.getLimit
import com.hippo.ehviewer.ui.tools.getOffset
import com.hippo.ehviewer.ui.tools.showNoButton
import com.hippo.ehviewer.util.FavouriteStatusRouter
import com.hippo.ehviewer.util.addTextToClipboard
import com.hippo.ehviewer.util.bgWork
import com.hippo.ehviewer.util.displayString
import com.hippo.ehviewer.wnacg.isWnacg
import com.hippo.ehviewer.wnacg.wnacgMissingPreview
import com.hippo.ehviewer.wnacg.wnacgPreviewPage
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import io.ktor.http.encodeURLParameter
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import moe.tarsin.coroutines.runSuspendCatching
import moe.tarsin.coroutines.runSwallowingWithUI
import moe.tarsin.navigate
import moe.tarsin.snackbar
import moe.tarsin.string

@Composable
context(_: CoroutineScope, _: DestinationsNavigator, _: DialogState, _: MainActivity, _: SnackbarHostState, _: SharedTransitionScope, _: TransitionsVisibilityScope)
fun GalleryDetailContent(
    galleryInfo: GalleryInfo,
    contentPadding: PaddingValues,
    getDetailError: String,
    onRetry: () -> Unit,
    voteTag: VoteTag,
    modifier: Modifier,
    state: LazyGridState = rememberLazyGridState(),
    // Fork: fresh links for previews that fail to load, see PreviewRefetcher
    previewRefetcher: PreviewRefetcher? = null,
    headerFlightVisible: Boolean = true,
) {
    val keylineMargin = dimensionResource(com.hippo.ehviewer.R.dimen.keyline_margin)
    val galleryDetail = galleryInfo.asGalleryDetail()
    val windowSizeClass = LocalWindowSizeClass.current
    val thumbColumns by Settings.thumbColumns.collectAsState()
    val readText = stringResource(R.string.read)
    val startPage by rememberInVM {
        EhDB.getReadProgressFlow(galleryInfo.gid)
    }.collectAsState(0)
    val readButtonText = if (startPage == 0) {
        readText
    } else {
        stringResource(R.string.read_from, startPage + 1)
    }
    val downloadState by DownloadManager.collectDownloadState(galleryInfo.gid)
    val downloadButtonText = when (downloadState) {
        DownloadInfo.STATE_INVALID -> stringResource(R.string.download)
        DownloadInfo.STATE_NONE -> stringResource(R.string.download_state_none)
        DownloadInfo.STATE_WAIT -> stringResource(R.string.download_state_wait)
        DownloadInfo.STATE_DOWNLOAD -> stringResource(R.string.download_state_downloading)
        DownloadInfo.STATE_FINISH -> stringResource(R.string.download_state_downloaded)
        DownloadInfo.STATE_FAILED -> stringResource(R.string.download_state_failed)
        else -> error("Invalid DownloadState!!!")
    }
    val downloadFirst = stringResource(R.string.pandachaika_download_first)
    fun onReadButtonClick() {
        // Fork: a gallery restored from PandaChika has no pages online, only its download
        if (galleryInfo.isRestored && downloadState != DownloadInfo.STATE_FINISH) {
            launch { snackbar(downloadFirst) }
            return
        }
        if (galleryDetail != null || downloadState != DownloadInfo.STATE_INVALID) {
            navToReader(galleryInfo.findBaseInfo(), startPage)
        }
    }
    fun onCategoryChipClick() {
        val category = galleryInfo.category
        if (category == EhUtils.NONE || category == EhUtils.PRIVATE || category == EhUtils.UNKNOWN) {
            return
        }
        navigate(ListUrlBuilder(category = category).asGalleryLinkDst())
    }
    fun onUploaderChipClick(galleryInfo: GalleryInfo) {
        val uploader = galleryInfo.uploader
        val disowned = uploader == "(Disowned)"
        if (uploader.isNullOrEmpty() || disowned) {
            return
        }
        navigate(ListUrlBuilder(mode = ListUrlBuilder.MODE_UPLOADER, keyword = uploader).asGalleryLinkDst())
    }

    fun onGalleryInfoCardClick() {
        galleryDetail ?: return
        launch {
            dialog { cont ->
                // Fork: a long press on a row picks part of it (a title) in a dialog over the sheet, which stays open
                var selecting by remember { mutableStateOf<SelectableSection?>(null) }
                // Fork: as liquid glass, like the dialogs
                EhModalBottomSheet(onDismissRequest = { cont.cancel() }) {
                    GalleryInfoBottomSheet(galleryDetail, onLongClick = { key, content -> selecting = SelectableSection(key, content) })
                }
                selecting?.let { SelectTextDialog(listOf(it), onDismiss = { selecting = null }) }
            }
        }
    }

    val filterAdded = stringResource(R.string.filter_added)
    fun showFilterUploaderDialog(galleryInfo: GalleryInfo) {
        val uploader = galleryInfo.uploader
        val disowned = uploader == "(Disowned)"
        if (uploader.isNullOrEmpty() || disowned) {
            return
        }
        launchIO {
            awaitConfirmationOrCancel {
                Text(text = stringResource(R.string.filter_the_uploader, uploader))
            }
            Filter(FilterMode.UPLOADER, uploader).remember()
            snackbar(filterAdded)
        }
    }
    fun onDownloadButtonClick() {
        galleryDetail ?: return
        if (DownloadManager.getDownloadState(galleryDetail.gid) == DownloadInfo.STATE_INVALID) {
            launchUI { startDownload(false, galleryDetail.galleryInfo) }
        } else {
            launch { confirmRemoveDownload(galleryDetail) }
        }
    }

    // Fork: galleries restored from PandaChika load previews from local archive or on-demand HTTP Range
    // (any total size; online single images > 2 MiB prompt before loading)
    val isRestoredDetail = galleryDetail != null && galleryDetail.isRestored
    val isDownloaded = downloadState == DownloadInfo.STATE_FINISH
    var forcePandaPreviews by rememberSaveable(galleryInfo.gid) { mutableStateOf(false) }
    val allowedOversizedPages = remember(galleryInfo.gid) { mutableStateSetOf<Int>() }
    val pandaPreviewState by produceState<PandaChaikaPreviews.PreviewState>(
        initialValue = PandaChaikaPreviews.PreviewState.Loading,
        galleryDetail?.gid,
        isRestoredDetail,
        isDownloaded,
        forcePandaPreviews,
    ) {
        if (!isRestoredDetail) {
            value = PandaChaikaPreviews.PreviewState.Unavailable
            return@produceState
        }
        value = PandaChaikaPreviews.PreviewState.Loading
        value = PandaChaikaPreviews.loadPreviews(galleryDetail.gid, allowLarge = forcePandaPreviews)
    }
    val pandaReady = pandaPreviewState as? PandaChaikaPreviews.PreviewState.Ready
    val blockedOversizedPages = remember(pandaReady, allowedOversizedPages.size) {
        pandaReady?.oversizedPages?.filterKeys { it !in allowedOversizedPages }.orEmpty()
    }
    val previewDetail = remember(galleryDetail, pandaReady) {
        when {
            galleryDetail == null -> null
            galleryDetail.isRestored && pandaReady != null -> galleryDetail.copy(previewList = pandaReady.previews)
            else -> galleryDetail
        }
    }
    val previews = previewDetail?.takeIf { it.previewList.isNotEmpty() }?.collectPreviewItems(
        totalPages = if (previewDetail.isRestored && pandaReady != null) pandaReady.previews.size else previewDetail.pages,
    )
    val downloadActionText = stringResource(R.string.download)
    val onPreviewClick: (Int) -> Unit = { page ->
        if (galleryDetail != null && galleryDetail.isRestored && downloadState != DownloadInfo.STATE_FINISH) {
            launch {
                val result = snackbar(downloadFirst, downloadActionText, true)
                if (result == SnackbarResult.ActionPerformed) {
                    onDownloadButtonClick()
                }
            }
        } else if (galleryDetail != null) {
            navToReader(galleryDetail.galleryInfo, page)
        }
    }
    val pandaPrefetchDistance = if (pandaReady?.fromLocal == true) 4 else 1
    when {
        !windowSizeClass.isExpanded -> FastScrollLazyVerticalGrid(
            columns = GridCells.Fixed(thumbColumns),
            state = state,
            contentPadding = contentPadding,
            modifier = modifier.padding(horizontal = keylineMargin),
            horizontalArrangement = Arrangement.spacedBy(dimensionResource(id = com.hippo.ehviewer.R.dimen.strip_item_padding)),
            verticalArrangement = Arrangement.spacedBy(dimensionResource(id = com.hippo.ehviewer.R.dimen.strip_item_padding_v)),
        ) {
            item(
                key = "header",
                span = { GridItemSpan(maxCurrentLineSpan) },
                contentType = "header",
            ) {
                GalleryDetailHeaderCard(
                    info = galleryInfo,
                    onInfoCardClick = ::onGalleryInfoCardClick,
                    onUploaderChipClick = ::onUploaderChipClick.partially1(galleryInfo),
                    onBlockUploaderIconClick = ::showFilterUploaderDialog.partially1(galleryInfo),
                    onCategoryChipClick = ::onCategoryChipClick,
                    modifier = Modifier.fillMaxWidth().padding(vertical = keylineMargin).cardFlightHeaderTarget(galleryInfo.gid, active = headerFlightVisible),
                    coverFlightActive = headerFlightVisible,
                )
            }
            item(
                key = "body",
                span = { GridItemSpan(maxCurrentLineSpan) },
                contentType = "body",
            ) {
                LocalPinnableContainer.current!!.run { remember { pin() } }
                Column {
                    Row {
                        FilledTonalButton(
                            onClick = ::onDownloadButtonClick,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.padding(horizontal = 4.dp).weight(1F),
                        ) {
                            Text(text = downloadButtonText, overflow = TextOverflow.Ellipsis, maxLines = 1)
                        }
                        Button(
                            onClick = ::onReadButtonClick,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.padding(horizontal = 4.dp).weight(1F),
                        ) {
                            Text(text = readButtonText, overflow = TextOverflow.Ellipsis, maxLines = 1)
                        }
                    }
                    if (getDetailError.isNotBlank()) {
                        GalleryDetailErrorTip(error = getDetailError, onClick = onRetry)
                    } else if (galleryDetail != null) {
                        BelowHeader(galleryDetail, voteTag)
                    } else {
                        Box(
                            modifier = Modifier.fillMaxSize().padding(keylineMargin),
                            contentAlignment = Alignment.Center,
                        ) {
                            ShapeLoadingIndicator()
                        }
                    }
                }
            }
            if (galleryDetail != null && galleryDetail.isRestored) {
                restoredNote(
                    previewState = pandaPreviewState,
                    remainingOversizedCount = blockedOversizedPages.size,
                    onLoadPreviews = { forcePandaPreviews = true },
                )
            }
            if (previewDetail != null && previews != null) {
                galleryPreview(
                    detail = previewDetail,
                    data = previews,
                    refetcher = previewRefetcher,
                    prefetchDistance = if (previewDetail.isRestored) pandaPrefetchDistance else null,
                    blockedOversizedPages = if (previewDetail.isRestored) blockedOversizedPages else emptyMap(),
                    onAllowOversizedPage = { allowedOversizedPages.add(it) },
                    onClick = onPreviewClick,
                )
            }
        }
        else -> FastScrollLazyVerticalGrid(
            columns = GridCells.Fixed(thumbColumns),
            state = state,
            contentPadding = contentPadding,
            modifier = modifier.padding(horizontal = keylineMargin),
            horizontalArrangement = Arrangement.spacedBy(dimensionResource(id = com.hippo.ehviewer.R.dimen.strip_item_padding)),
            verticalArrangement = Arrangement.spacedBy(dimensionResource(id = com.hippo.ehviewer.R.dimen.strip_item_padding_v)),
        ) {
            item(
                key = "header",
                span = { GridItemSpan(maxCurrentLineSpan) },
                contentType = "header",
            ) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    GalleryDetailHeaderCard(
                        info = galleryInfo,
                        onInfoCardClick = ::onGalleryInfoCardClick,
                        onUploaderChipClick = ::onUploaderChipClick.partially1(galleryInfo),
                        onBlockUploaderIconClick = ::showFilterUploaderDialog.partially1(galleryInfo),
                        onCategoryChipClick = ::onCategoryChipClick,
                        modifier = Modifier.width(dimensionResource(id = com.hippo.ehviewer.R.dimen.gallery_detail_card_landscape_width)).padding(vertical = keylineMargin).cardFlightHeaderTarget(galleryInfo.gid, active = headerFlightVisible),
                        coverFlightActive = headerFlightVisible,
                    )
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Spacer(modifier = modifier.height(16.dp))
                        Button(
                            onClick = ::onReadButtonClick,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.height(56.dp).padding(horizontal = 16.dp).width(192.dp),
                        ) {
                            Text(text = readButtonText, overflow = TextOverflow.Ellipsis, maxLines = 1)
                        }
                        Spacer(modifier = modifier.height(24.dp))
                        FilledTonalButton(
                            onClick = ::onDownloadButtonClick,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.height(56.dp).padding(horizontal = 16.dp).width(192.dp),
                        ) {
                            Text(text = downloadButtonText, overflow = TextOverflow.Ellipsis, maxLines = 1)
                        }
                    }
                }
            }
            item(
                key = "body",
                span = { GridItemSpan(maxCurrentLineSpan) },
                contentType = "body",
            ) {
                LocalPinnableContainer.current!!.run { remember { pin() } }
                Column {
                    if (getDetailError.isNotBlank()) {
                        GalleryDetailErrorTip(error = getDetailError, onClick = onRetry)
                    } else if (galleryDetail != null) {
                        BelowHeader(galleryDetail, voteTag)
                    } else {
                        Box(
                            modifier = Modifier.fillMaxSize().padding(keylineMargin),
                            contentAlignment = Alignment.Center,
                        ) {
                            ShapeLoadingIndicator()
                        }
                    }
                }
            }
            if (galleryDetail != null && galleryDetail.isRestored) {
                restoredNote(
                    previewState = pandaPreviewState,
                    remainingOversizedCount = blockedOversizedPages.size,
                    onLoadPreviews = { forcePandaPreviews = true },
                )
            }
            if (previewDetail != null && previews != null) {
                galleryPreview(
                    detail = previewDetail,
                    data = previews,
                    refetcher = previewRefetcher,
                    prefetchDistance = if (previewDetail.isRestored) pandaPrefetchDistance else null,
                    blockedOversizedPages = if (previewDetail.isRestored) blockedOversizedPages else emptyMap(),
                    onAllowOversizedPage = { allowedOversizedPages.add(it) },
                    onClick = onPreviewClick,
                )
            }
        }
    }
}

@Composable
context(ctx: Context, _: CoroutineScope, _: DestinationsNavigator, _: DialogState, _: SnackbarHostState)
fun BelowHeader(galleryDetail: GalleryDetail, voteTag: VoteTag) {
    @Composable
    fun EhIconButton(
        icon: ImageVector,
        text: String,
        onClick: () -> Unit,
        buttonModifier: Modifier = Modifier,
    ) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (buttonModifier === Modifier) {
            FilledTertiaryIconButton(onClick = onClick) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                )
            }
        } else {
            Box(modifier = buttonModifier, contentAlignment = Alignment.Center) {
                Box(Modifier.wrapContentSize(unbounded = true)) {
                    FilledTertiaryIconButton(onClick = onClick) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                        )
                    }
                }
            }
        }
        Text(text = text)
    }

    @Composable
    fun GalleryDetailComment(commentsList: List<GalleryComment>) {
        val maxShowCount = 2
        val commentText = when {
            commentsList.isEmpty() -> stringResource(R.string.no_comments)
            commentsList.size <= maxShowCount -> stringResource(R.string.no_more_comments)
            else -> stringResource(R.string.more_comment)
        }
        val shownComments = commentsList.take(maxShowCount)
        val commentPageEntry = currentPageEntry()
        val density = LocalDensity.current
        val itemVerticalPaddingPx = with(density) { 4.dp.toPx() }
        var cardHeightPx by remember { mutableFloatStateOf(0f) }
        fun navigateToCommentScreen() {
            CommentFlight.start(
                gid = galleryDetail.gid,
                fromEntry = commentPageEntry,
                cardHeightPx = cardHeightPx,
                previewTopOffsetPx = if (shownComments.isNotEmpty()) itemVerticalPaddingPx else 0f,
            )
            navigate(GalleryCommentsScreenDestination(galleryDetail.gid))
        }
        // Fork: translated like on the comments page, if set to, see translate/CommentTranslations.kt
        val apiUrl by Settings.commentTranslateApiUrl.collectAsState()
        val apiModel by Settings.commentTranslateModel.collectAsState()
        val autoTranslate by Settings.commentTranslateAuto.collectAsState()
        val translateInDetail by Settings.commentTranslateInDetail.collectAsState()
        val translateTarget by Settings.commentTranslateTarget.collectAsState()
        val translate = apiUrl.isNotBlank() && apiModel.isNotBlank() && autoTranslate && translateInDetail
        LaunchedEffect(shownComments, translate, translateTarget) {
            if (translate) CommentTranslations.request(shownComments)
        }
        val originalShown = remember { mutableStateSetOf<Long>() }
        // Fork: the contents list of an anthology and the pages of its mind control work, marked, see ui/main/AnthologyMarks.kt
        val anthologyMarks = rememberAnthologyMarks(galleryDetail.gid, galleryDetail.pages, commentsList)
        val anthologyContext = LocalContext.current
        val mihonMissing = stringResource(R.string.mihon_not_installed)
        val originalLabel = stringResource(R.string.comment_original)
        val translationLabel = stringResource(R.string.select_text_translation)
        val commentFlightTransitioning = isCommentFlightSourceTransitioning(galleryDetail.gid)
        CommentFlightCardSource(gid = galleryDetail.gid) { cardModifier, contentModifier ->
            CrystalCard(
                modifier = Modifier
                    .onGloballyPositioned { coords ->
                        if (!commentFlightTransitioning) {
                            cardHeightPx = coords.size.height.toFloat()
                        }
                    }
                    .then(cardModifier),
            ) {
                Column(modifier = contentModifier) {
                    shownComments.forEach { item ->
                        GalleryCommentCard(
                            modifier = Modifier.padding(vertical = 4.dp),
                            comment = item,
                            onCardClick = ::navigateToCommentScreen,
                            onUserClick = ::navigateToCommentScreen,
                            onUrlClick = {
                                if (it.startsWith(ANTHOLOGY_LINK)) {
                                    launch {
                                        anthologyMarks.handleAnthologyLink(
                                            it,
                                            anthologyContext,
                                            galleryDetail,
                                            showContents = { withUIContext { navigateToCommentScreen() } },
                                            onMihonMissing = { snackbar(mihonMissing) },
                                        )
                                    }
                                } else if (it.startsWith("#c")) {
                                    navigateToCommentScreen()
                                } else {
                                    if (!jumpToReaderByPage(it, galleryDetail, anthologyMarks.contents)) if (!navWithUrl(it)) openBrowser(it)
                                }
                            },
                            maxLines = 5,
                            ellipsis = true,
                            processComment = { c, ig -> anthologyMarks.decorate(c.comment.parseAsHtml(imageGetter = ig), item, original = c.comment == item.comment, hintFirst = true) },
                            translation = if (translate) CommentTranslations.stateOf(item) else null,
                            showOriginal = item.id in originalShown,
                            onToggleOriginal = { if (!originalShown.remove(item.id)) originalShown.add(item.id) },
                            onRetryTranslation = { CommentTranslations.request(listOf(item), retry = true) },
                            onRetranslate = { CommentTranslations.retranslate(item) },
                            // Fork: a long press picks part of the comment or of its translation, see ui/tools/SelectTextDialog.kt
                            onCardLongClick = {
                                launch {
                                    val translation = if (translate) CommentTranslations.stateOf(item) else null
                                    awaitSelectText(item.selectableSections(translation, originalLabel, translationLabel))
                                }
                            },
                        )
                    }
                    Box(
                        modifier = Modifier
                            .commentFlightMoreButton(galleryDetail.gid)
                            .fillMaxWidth()
                            .padding(bottom = dimensionResource(id = com.hippo.ehviewer.R.dimen.strip_item_padding_v))
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(onClick = ::navigateToCommentScreen),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(commentText)
                    }
                }
            }
        }
    }
    suspend fun showNewerVersionDialog() {
        val items = galleryDetail.newerVersions.map {
            string(R.string.newer_version_title, it.title, it.posted)
        }
        val selected = awaitSelectItem(items)
        val info = galleryDetail.newerVersions[selected]
        withUIContext {
            // Can't use GalleryInfoArgs as thumbKey is null
            navigate(info.gid asDstWith info.token)
        }
    }
    val keylineMargin = dimensionResource(com.hippo.ehviewer.R.dimen.keyline_margin)
    Spacer(modifier = Modifier.size(keylineMargin))
    val chapterSlice = remember(galleryDetail.gid) { AnthologyChapters.decode(galleryDetail.gid) }
    var anthologyContents by remember(galleryDetail.gid, galleryDetail.comments) {
        mutableStateOf(
            if (chapterSlice == null) {
                AnthologyMatches.contentsOf(galleryDetail.gid, galleryDetail.pages, galleryDetail.comments.comments)
            } else {
                null
            },
        )
    }
    if (chapterSlice == null && anthologyContents == null) {
        LaunchedEffect(galleryDetail.gid) {
            withIOContext { AnthologyChapters.ensureContents(galleryDetail) }?.let { anthologyContents = it }
        }
    }
    if (chapterSlice != null) {
        val parentTitle = galleryDetail.parent
            ?: AnthologyChapters.parentTitleOf(chapterSlice.parentGid)
            ?: "#${chapterSlice.parentGid}"
        CrystalCard(
            onClick = { navigate(chapterSlice.parentGid asDstWith galleryDetail.token) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        ) {
            Text(
                text = stringResource(R.string.anthology_chapter_parent_banner, parentTitle, chapterSlice.first, chapterSlice.last),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        Spacer(modifier = Modifier.size(keylineMargin))
    } else {
        val currentContents = anthologyContents
        if (currentContents != null) {
            val checkedMap by AnthologyChapters.checkedByParent.collectAsState()
            val checkedSet = checkedMap[galleryDetail.gid].orEmpty()
            val entryGids = remember(galleryDetail.gid, currentContents) {
                currentContents.entries.mapNotNull { AnthologyChapters.encodeGid(galleryDetail.gid, it.first, it.last) }
            }
            val checkedCount = remember(entryGids, checkedSet) { entryGids.count { it in checkedSet } }
            var chapterFavRevision by remember { mutableIntStateOf(0) }
            LaunchedEffect(Unit) {
                FavouriteStatusRouter.globalFlow.collect { chapterFavRevision++ }
            }
            val localFavCount by produceState(0, entryGids, chapterFavRevision) {
                value = withIOContext { entryGids.count { EhDB.containLocalFavorites(it) } }
            }
            val allChaptersFavorited = entryGids.isNotEmpty() && localFavCount >= entryGids.size
            var favoritingAll by remember { mutableStateOf(false) }
            val alreadyFavoritedMsg = stringResource(R.string.anthology_chapters_favorited_all_already)
            val undoLabel = stringResource(R.string.anthology_chapters_favorite_all_undo)
            val buttonLabel = if (checkedCount > 0) {
                stringResource(R.string.anthology_split_chapters_progress, checkedCount, entryGids.size)
            } else {
                stringResource(R.string.anthology_split_chapters, entryGids.size)
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = { navigate(AnthologyChaptersScreenDestination(galleryDetail.gid, galleryDetail.token)) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(text = buttonLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalButton(
                    onClick = {
                        if (favoritingAll) return@FilledTonalButton
                        favoritingAll = true
                        launchIO {
                            val added = try {
                                AnthologyChapters.favoriteAllLocally(galleryDetail, currentContents)
                            } finally {
                                favoritingAll = false
                            }
                            if (added.isEmpty()) {
                                snackbar(alreadyFavoritedMsg)
                            } else {
                                val msg = ctx.getString(R.string.anthology_chapters_favorited_all_added, added.size)
                                val res = snackbar(msg, actionLabel = undoLabel, duration = SnackbarDuration.Long)
                                if (res == SnackbarResult.ActionPerformed) {
                                    AnthologyChapters.removeLocalFavorites(added)
                                    snackbar(ctx.getString(R.string.anthology_chapters_favorite_all_undone, added.size))
                                }
                            }
                        }
                    },
                    enabled = !favoritingAll && entryGids.isNotEmpty(),
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                ) {
                    Icon(
                        imageVector = if (allChaptersFavorited) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            if (allChaptersFavorited) R.string.anthology_chapters_all_favorited_short else R.string.anthology_chapters_favorite_all_short,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(modifier = Modifier.size(keylineMargin))
        }
    }
    if (galleryDetail.newerVersions.isNotEmpty()) {
        Box(contentAlignment = Alignment.Center) {
            CrystalCard(
                onClick = { launchIO { showNewerVersionDialog() } },
                modifier = Modifier.fillMaxWidth().height(32.dp),
            ) {
            }
            Text(text = stringResource(id = R.string.newer_version_available))
        }
        Spacer(modifier = Modifier.size(keylineMargin))
    }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
    ) {
        val favSlot by FavouriteStatusRouter.collectAsState(galleryDetail) { it }
        val favButtonText = if (favSlot != NOT_FAVORITED) {
            galleryDetail.favoriteName ?: stringResource(id = R.string.local_favorites)
        } else {
            stringResource(id = R.string.not_favorited)
        }
        val favoritesLock = remember { MutatorMutex() }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val removeSucceed = stringResource(R.string.remove_from_favorite_success)
            val addSucceed = stringResource(R.string.add_to_favorite_success)
            // val removeFailed = stringResource(R.string.remove_from_favorite_failure)
            val addFailed = stringResource(R.string.add_to_favorite_failure)
            val movedToLocal = stringResource(R.string.moved_to_local_favorites)
            fun toggleFavorite(choose: Boolean) = launchIO {
                favoritesLock.mutate {
                    runSuspendCatching {
                        // Fork: a tap moves between the local and the cloud favorites, a long press asks as before
                        if (choose) modifyFavorites(galleryDetail, true) else cycleFavorite(galleryDetail)
                    }.onSuccess { add ->
                        if (add) {
                            snackbar(addSucceed)
                        } else if (galleryDetail.favoriteSlot == LOCAL_FAVORITED) {
                            snackbar(movedToLocal)
                        } else {
                            snackbar(removeSucceed)
                        }
                    }.onFailure {
                        // TODO: We don't know if it's add or remove
                        snackbar(addFailed)
                    }
                }
            }
            // Fork: a tap moves between the local and the default cloud collection (see cycleFavorite), a long press asks
            FavoriteToggleButton(
                checked = favSlot != NOT_FAVORITED,
                onClick = { toggleFavorite(choose = false) },
                onLongClick = { toggleFavorite(choose = true) },
                onLongClickLabel = stringResource(R.string.add_favorites_dialog_title),
            ) {
                Icon(
                    imageVector = getFavoriteIcon(favSlot != NOT_FAVORITED),
                    contentDescription = null,
                )
            }
            Text(text = favButtonText)
        }
        val detailPageEntry = currentPageEntry()
        val similarQuery = remember(galleryDetail.title, galleryDetail.titleJpn) {
            similarTitleQuery(galleryDetail.title, galleryDetail.titleJpn)
        }
        // Fork: only the circular search icon button morphs inside a rounded capsule into the 1- or 2-line title in
        // the search bar, and morphs back into the icon button on return; the "相似画廊" label stays in place
        val similarFlight = if (similarQuery != null) Modifier.queryFlight(similarQuery) else Modifier
        EhIconButton(
            icon = Icons.Default.Search,
            text = stringResource(id = R.string.similar_gallery),
            buttonModifier = similarFlight,
            onClick = {
                val artistTag = galleryDetail.tagGroups.artistTag()
                if (null != similarQuery) {
                    TagFlight.startQuery(similarQuery, detailPageEntry)
                    navigate(
                        ListUrlBuilder(
                            mode = ListUrlBuilder.MODE_NORMAL,
                            keyword = similarQuery,
                        ).asGalleryLinkDst(),
                    )
                } else if (artistTag != null) {
                    // Fork: the artist tag flies, when shown, see TagFlight
                    TagFlight.start(artistTag, detailPageEntry)
                    navigate(
                        ListUrlBuilder(
                            mode = ListUrlBuilder.MODE_TAG,
                            keyword = artistTag,
                        ).asGalleryLinkDst(),
                    )
                } else if (null != galleryDetail.uploader) {
                    navigate(
                        ListUrlBuilder(
                            mode = ListUrlBuilder.MODE_UPLOADER,
                            keyword = galleryDetail.uploader,
                        ).asGalleryLinkDst(),
                    )
                }
            },
        )
        val signInFirst = stringResource(R.string.sign_in_first)
        val noArchive = stringResource(R.string.no_archives)
        val downloadStarted = stringResource(R.string.download_archive_started)
        val downloadFailed = stringResource(R.string.download_archive_failure)
        val archiveResult = remember(galleryDetail) {
            async(Dispatchers.IO + Job(), CoroutineStart.LAZY) {
                with(galleryDetail) {
                    EhEngine.getArchiveList(gid, token)
                }
            }
        }
        fun showArchiveDialog() {
            launchIO {
                if (galleryDetail.apiUid < 0) {
                    snackbar(signInFirst)
                } else {
                    runSuspendCatching {
                        val (archiveList, funds) = bgWork { archiveResult.await() }
                        if (archiveList.isEmpty()) {
                            snackbar(noArchive)
                        } else {
                            val selected = showNoButton {
                                ArchiveList(
                                    funds = funds,
                                    items = archiveList,
                                    onItemClick = { resume(it) },
                                )
                            }
                            EhUtils.downloadArchive(galleryDetail, selected)
                            snackbar(downloadStarted)
                        }
                    }.onFailure {
                        when (it) {
                            is NoHathClientException -> snackbar(it.message!!)
                            is EhException -> snackbar(it.displayString())
                            else -> {
                                logcat(it)
                                snackbar(downloadFailed)
                            }
                        }
                    }
                }
            }
        }
        if (chapterSlice == null) {
            EhIconButton(
                icon = Icons.Default.FolderZip,
                text = stringResource(id = R.string.archive),
                onClick = ::showArchiveDialog,
            )
            val torrentText = stringResource(R.string.torrent_count, galleryDetail.torrentCount)
            val noTorrents = stringResource(R.string.no_torrents)
            val torrentResult = remember(galleryDetail) {
                async(Dispatchers.IO + Job(), CoroutineStart.LAZY) {
                    parZip(
                        { EhEngine.getTorrentList(galleryDetail.gid, galleryDetail.token) },
                        { EhEngine.getTorrentKey() },
                        { list, key -> list to key },
                    )
                }
            }
            suspend fun showTorrentDialog() {
                val (torrentList, key) = bgWork { torrentResult.await() }
                if (torrentList.isEmpty()) {
                    snackbar(noTorrents)
                } else {
                    val selected = showNoButton(false) {
                        TorrentList(
                            items = torrentList,
                            onItemClick = { resume(it) },
                        )
                    }
                    val hash = selected.url.dropLast(8).takeLast(40)
                    val name = selected.name.encodeURLParameter()
                    val tracker = EhUrl.getTrackerUrl(galleryDetail.gid, key).encodeURLParameter()
                    val link = "magnet:?xt=urn:btih:$hash&dn=$name&tr=$tracker"
                    val intent = Intent(Intent.ACTION_VIEW, link.toUri())
                    try {
                        ctx.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        withUIContext { addTextToClipboard(link, true) }
                    }
                }
            }
            EhIconButton(
                icon = EhIcons.Default.Magnet,
                text = torrentText,
                onClick = {
                    launchIO {
                        when {
                            galleryDetail.torrentCount <= 0 -> snackbar(noTorrents)
                            else -> runSwallowingWithUI { showTorrentDialog() }
                        }
                    }
                },
            )
        }
    }
    Spacer(modifier = Modifier.size(keylineMargin))
    if (chapterSlice == null) {
        fun getAllRatingText(rating: Float, ratingCount: Int): String = string(
            R.string.rating_text,
            string(getRatingText(rating)),
            rating,
            ratingCount,
        )
        var ratingText by rememberSaveable {
            mutableStateOf(getAllRatingText(galleryDetail.rating, galleryDetail.ratingCount))
        }
        val rateSucceed = stringResource(R.string.rate_successfully)
        val rateFailed = stringResource(R.string.rate_failed)
        val signInFirst = stringResource(R.string.sign_in_first)
        fun showRateDialog() {
            launchIO {
                if (galleryDetail.apiUid < 0) {
                    snackbar(signInFirst)
                    return@launchIO
                }
                val pendingRating = awaitResult(galleryDetail.rating.coerceAtLeast(.5f), title = R.string.rate) {
                    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        var text by remember { mutableIntStateOf(getRatingText(expectedValue)) }
                        Text(text = stringResource(id = text), style = MaterialTheme.typography.bodyLarge)
                        Spacer(modifier = Modifier.size(keylineMargin))
                        GalleryRatingBar(
                            rating = expectedValue,
                            onRatingChange = {
                                expectedValue = it.coerceAtLeast(.5f)
                                text = getRatingText(expectedValue)
                            },
                        )
                    }
                }
                galleryDetail.runSuspendCatching {
                    EhEngine.rateGallery(apiUid, apiKey, gid, token, pendingRating)
                }.onSuccess { result ->
                    galleryDetail.apply {
                        rating = result.rating
                        ratingCount = result.ratingCount
                    }
                    ratingText = getAllRatingText(result.rating, result.ratingCount)
                    snackbar(rateSucceed)
                }.onFailure {
                    logcat(it)
                    snackbar(rateFailed)
                }
            }
        }
        CrystalCard(onClick = ::showRateDialog) {
            Column(
                modifier = Modifier.padding(8.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GalleryDetailRating(rating = galleryDetail.rating)
                Spacer(modifier = Modifier.size(keylineMargin))
                Text(text = ratingText)
            }
        }
        Spacer(modifier = Modifier.size(keylineMargin))
    }
    val tags = galleryDetail.tagGroups
    if (tags.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = stringResource(id = R.string.no_tags))
        }
    } else {
        val copy = stringResource(android.R.string.copy)
        val copyTrans = stringResource(R.string.copy_trans)
        val showDefine = stringResource(R.string.show_definition)
        val addFilter = stringResource(R.string.add_filter)
        val filterAdded = stringResource(R.string.filter_added)
        val upTag = stringResource(R.string.tag_vote_up)
        val downTag = stringResource(R.string.tag_vote_down)
        val withDraw = stringResource(R.string.tag_vote_withdraw)
        val mihonNotInstalled = stringResource(R.string.mihon_not_installed)
        fun search(tag: String) = navigate(ListUrlBuilder(mode = ListUrlBuilder.MODE_TAG, keyword = tag).asGalleryLinkDst())
        // Fork: the tag tapped flies into the search bar of its list, see TagFlight
        val pageEntry = currentPageEntry()
        GalleryTags(
            tagGroups = tags,
            onTagClick = { tag ->
                TagFlight.start(tag, pageEntry)
                search(tag)
            },
            onTagLongClick = { tag, translation, vote ->
                val rawValue = tag.substringAfter(':')
                launchIO {
                    awaitSelectAction {
                        onSelect(ctx.getString(R.string.search_bar_hint, tag)) {
                            withUIContext { search(tag) }
                        }
                        // Fork: a global search in Mihon of the tag, and of its translation (often the Japanese name)
                        listOf(rawValue, translation).distinct().forEach { query ->
                            onSelect(ctx.getString(R.string.search_in_mihon_query, query)) {
                                if (!MihonSearch.search(ctx, query)) snackbar(mihonNotInstalled)
                            }
                        }
                        onSelect(copy) {
                            addTextToClipboard(tag)
                        }
                        if (rawValue != translation) {
                            onSelect(copyTrans) {
                                addTextToClipboard(translation)
                            }
                        }
                        onSelect(showDefine) {
                            openBrowser(EhUrl.getTagDefinitionUrl(rawValue))
                        }
                        onSelect(addFilter) {
                            awaitConfirmationOrCancel { Text(text = stringResource(R.string.filter_the_tag, tag)) }
                            Filter(FilterMode.TAG, tag).remember()
                            snackbar(filterAdded)
                        }
                        if (galleryDetail.apiUid >= 0) {
                            when (vote) {
                                VoteStatus.None -> {
                                    onSelect(upTag) { galleryDetail.voteTag(tag, 1) }
                                    onSelect(downTag) { galleryDetail.voteTag(tag, -1) }
                                }
                                VoteStatus.Up -> onSelect(withDraw) { galleryDetail.voteTag(tag, -1) }
                                VoteStatus.Down -> onSelect(withDraw) { galleryDetail.voteTag(tag, 1) }
                            }
                        }
                    }()
                }
            },
        )
    }
    Spacer(modifier = Modifier.size(keylineMargin))
    if (Settings.showComments.value && chapterSlice == null) {
        GalleryDetailComment(galleryDetail.comments.comments)
        Spacer(modifier = Modifier.size(dimensionResource(id = com.hippo.ehviewer.R.dimen.strip_item_padding_v)))
    }
}

@StringRes
private fun getRatingText(rating: Float): Int = when ((rating * 2).roundToInt()) {
    1 -> R.string.rating1
    2 -> R.string.rating2
    3 -> R.string.rating3
    4 -> R.string.rating4
    5 -> R.string.rating5
    6 -> R.string.rating6
    7 -> R.string.rating7
    8 -> R.string.rating8
    9 -> R.string.rating9
    10 -> R.string.rating10
    else -> R.string.rating_none
}

private fun List<GalleryTagGroup>.artistTag() = find { (ns, _) -> ns == TagNamespace.Artist || ns == TagNamespace.Cosplayer }?.let { (ns, tags) -> "${ns.value}:${tags[0].text}" }

@Composable
context(_: Context)
private fun GalleryDetail.collectPreviewItems(totalPages: Int = pages) = rememberInVM(previewList to totalPages) {
    val pageSize = previewList.size
    val pages = totalPages
    val previewPagesMap = previewList.associateBy { it.position } as MutableMap
    Pager(
        PagingConfig(
            pageSize = pageSize,
            prefetchDistance = pageSize.coerceAtMost(100),
            initialLoadSize = pageSize,
            jumpThreshold = 2 * pageSize,
        ),
    ) {
        object : PagingSource<Int, GalleryPreview>() {
            override fun getRefreshKey(state: PagingState<Int, GalleryPreview>) = state.getClippedRefreshKey()
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, GalleryPreview> = withIOContext {
                val key = params.key ?: 0
                val up = getOffset(params, key, pages)
                val end = (up + getLimit(params, key) - 1).coerceAtMost(pages - 1)
                runSuspendCatching {
                    (up..end).filterNot { it in previewPagesMap }.map { it / pageSize }.toSet()
                        .parMap(concurrency = Settings.multiThreadDownload.value) { page ->
                            // Fork: those of an album of 紳士漫畫 from its pages, see wnacg/; of a split chapter from its slice
                            if (isWnacg(gid)) return@parMap wnacgPreviewPage(gid, page, pageSize)
                            if (isAnthologyChapter(gid)) return@parMap AnthologyChapters.previewPage(gid, token, page, pageSize)
                            val url = EhUrl.getGalleryDetailUrl(gid, token, page)
                            EhEngine.getPreviewList(url).previews
                        }.flattenForEach {
                            previewPagesMap[it.position] = it
                            if (Settings.preloadThumbAggressively.value && !isRestored) {
                                imageRequest(it) { justDownload() }.executeIn(viewModelScope)
                            }
                        }
                }.foldToLoadResult {
                    // Fork: an album of 紳士漫畫 may show fewer pages than it tells
                    if (isWnacg(gid)) (up..end).forEach { previewPagesMap.getOrPut(it) { wnacgMissingPreview(it) } }
                    if (isAnthologyChapter(gid)) (up..end).forEach { previewPagesMap.getOrPut(it) { AnthologyChapters.missingPreview(it) } }
                    val r = (up..end).map { requireNotNull(previewPagesMap[it]) }
                    val prevK = if (up <= 0 || r.isEmpty()) null else up
                    val nextK = if (end == pages - 1) null else end + 1
                    LoadResult.Page(r, prevK, nextK, up, pages - end - 1)
                }
            }
            override val jumpingSupported = true
        }
    }.flow.cachedIn(viewModelScope)
}.collectAsLazyPagingItems()

context(_: Context)
private fun LazyGridScope.galleryPreview(
    detail: GalleryDetail,
    data: LazyPagingItems<GalleryPreview>,
    refetcher: PreviewRefetcher?,
    prefetchDistance: Int? = null,
    blockedOversizedPages: Map<Int, Long> = emptyMap(),
    onAllowOversizedPage: (Int) -> Unit = {},
    onClick: (Int) -> Unit,
) {
    val isV2Thumb = detail.previewList.first() is V2GalleryPreview
    val distance = prefetchDistance ?: if (isV2Thumb) 20 else 6
    items(
        count = data.itemCount,
        key = data.itemKey(key = { item -> item.position }),
        contentType = { "preview" },
    ) { index ->
        val oversizedBytes = blockedOversizedPages[index]
        if (oversizedBytes != null) {
            OversizedPandaPreviewItem(index, oversizedBytes) { onAllowOversizedPage(index) }
        } else {
            val item = data[index]
            EhPreviewItem(item, index, refetcher) { onClick(index) }
        }
        if (blockedOversizedPages.isEmpty()) {
            PrefetchAround(data, index, distance) { imageRequest(it) }
        } else {
            val beforeIdx = (index - distance).coerceAtLeast(0)
            if (beforeIdx !in blockedOversizedPages) {
                data.peek(beforeIdx)?.let { fetchBefore ->
                    LaunchedEffect(fetchBefore) { imageRequest(fetchBefore).execute() }
                }
            }
            val afterIdx = (index + distance).coerceAtMost(data.itemCount - 1)
            if (afterIdx !in blockedOversizedPages) {
                data.peek(afterIdx)?.let { fetchAhead ->
                    LaunchedEffect(fetchAhead) { imageRequest(fetchAhead).execute() }
                }
            }
        }
    }
}

/**
 * Fork: the search of the similar galleries of a gallery, its title as a phrase: the Japanese title first, as
 * translations of the same work by different groups usually keep the original Japanese title while their romaji or
 * English titles differ; quotes inside would end the phrase. Null without a title.
 */
fun similarTitleQuery(title: String?, titleJpn: String?): String? = (EhUtils.extractTitle(titleJpn) ?: EhUtils.extractTitle(title))
    ?.replace('"', ' ')?.trim()?.ifEmpty { null }?.let { "\"$it\"" }
